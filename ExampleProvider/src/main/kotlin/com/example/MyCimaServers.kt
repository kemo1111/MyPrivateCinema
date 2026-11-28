package com.example

import java.util.Base64

/**
 * v41: custom server handling for MyCima (extends v40).
 *
 * Why loadExtractor alone is not enough (verified live 2026-11-28 on
 * mycima.house, film Ebenezer 2026):
 *
 *  - A detail page has only 2 servers, both li[data-watch] on
 *    mycima-my.com, and every iframe on the page has an empty src.
 *    loadExtractor does not know either host, so loadLinks returned
 *    false and the film opened details with no playable server.
 *  - Server 1, edn_player / my_player: a custom ArtPlayer page.
 *    The real video is hidden in JS:
 *        const videoUrl = "https:\/\/ednlink.cddn.space\/watch\/...mp4";
 *    with qualities built as videoUrl.replace('v.mp4', '1080.mp4')
 *    (and 720/480/360). The direct mp4 answers 200 video/mp4 with or
 *    without a Referer. When the URL has no "v.mp4" in it (Ebenezer),
 *    all four quality replacements are no-ops, so they collapse to one
 *    link. When it holds an .m3u8, the page uses it directly.
 *    The ArtPlayer page lists exactly ONE videoUrl - there are no
 *    extra mirrors or qualities hidden in it (checked 2026-11-28:
 *    edn_player.html has a single videoUrl and no other video URL).
 *    So 1 edn link is correct, never fake extra quality links.
 *  - Server 2, vidoneplayer: a base64 blob (63 chars, no padding)
 *    decoding to an okstream.online embed page. v40 handed that page
 *    to loadExtractor, which returned nothing - that is why v40 showed
 *    only ONE server. The embed page is packed JS, not a direct file.
 *    Crucially, okstream answers the full player page (9,415 bytes)
 *    with NO Referer header, but answers "Video embed restricted for
 *    this domain" (38 bytes) when ANY Referer is sent - including
 *    mycima.house. So it must be fetched and played with NO Referer.
 *    v41 unpacks the packed JS itself (see unpackPackedJs) and takes
 *    the JWPlayer sources file straight out of it.
 *  - Other redirect servers on mycima-my.com use the same trick:
 *    mycimafsd= decodes to a fastvip.space embed, slp_watch= decodes
 *    to a direct mp4 download (linkfas2.ecotabia.online). They are all
 *    handled by the generic redirectTarget() below - decode the base64
 *    blob, then hand the real URL to loadExtractor (or use it directly
 *    when it is already a media file).
 *
 * This object is pure string parsing (no network, unit-testable). The
 * provider does the fetching and calls back with ExtractorLinks.
 */
object MyCimaServers {
    data class EdnLink(val quality: Int, val label: String, val url: String)

    /** Quality 0 = "auto" (the page default, quality unknown). */
    const val AUTO_QUALITY = 0

    fun isArtPlayer(url: String): Boolean =
        url.contains("mycima-my.com") && (url.contains("edn_player=") || url.contains("my_player="))

    fun isVidone(url: String): Boolean = url.contains("vidoneplayer=")

    fun isOkstream(url: String): Boolean = url.contains("okstream.online")

    /** The videoUrl value of an ArtPlayer page, with JS escapes undone
     * (\/ -> /). Null when the page has no videoUrl. */
    fun artVideoUrl(html: String): String? {
        val raw = Regex("""videoUrl\s*=\s*"((?:[^"\\]|\\.)*)"""").find(html)?.groupValues?.getOrNull(1)
            ?: return null
        val unescaped = raw.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\")
        return unescaped.trim().takeIf { it.startsWith("http") }
    }

    /** Links for an ArtPlayer page, mirroring the page JS exactly:
     * auto first, then 1080/720/480/360 via replaceFirst("v.mp4", ...),
     * de-duplicated by URL (for Ebenezer the four replacements are
     * no-ops, so the result is a single link). An .m3u8 videoUrl is
     * returned alone. Empty when the page has no videoUrl. */
    fun artLinks(html: String): List<EdnLink> {
        val videoUrl = artVideoUrl(html) ?: return emptyList()
        if (videoUrl.contains(".m3u8")) return listOf(EdnLink(AUTO_QUALITY, "auto", videoUrl))
        val out = linkedMapOf<String, EdnLink>()
        out[videoUrl] = EdnLink(AUTO_QUALITY, "auto", videoUrl)
        for (q in listOf(1080, 720, 480, 360)) {
            val u = videoUrl.replaceFirst("v.mp4", "$q.mp4")
            if (u !in out) out[u] = EdnLink(q, "${q}p", u)
        }
        return out.values.toList()
    }

    /** Base64-decode one blob to a URL (padding-tolerant and URL-safe
     * tolerant: the live blobs have no '=' padding). Null when the blob
     * is not valid base64 or does not decode to an http(s) URL. */
    private fun decodeB64ToUrl(blob: String): String? {
        return try {
            val norm = blob.replace('-', '+').replace('_', '/')
            val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8).trim()
            decoded.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        } catch (_: Exception) {
            null
        }
    }

    /** Decode a vidoneplayer= base64 blob (padding-tolerant: the live
     * value is 63 chars with no '='). Returns the embed URL, or null. */
    fun vidoneTarget(url: String): String? {
        val blob = Regex("""vidoneplayer=([A-Za-z0-9+/=_-]+)""").find(url)?.groupValues?.getOrNull(1)
            ?: return null
        return decodeB64ToUrl(blob)
    }

    /** Any mycima-my.com base64 redirect: the query holds a base64 blob
     * (vidoneplayer=, mycimafsd=, slp_watch=, ...) decoding to the real
     * embed/file URL. edn_player / my_player ids do NOT decode to http,
     * so they are skipped and return null. First decodable value wins. */
    fun redirectTarget(url: String): String? {
        if (!url.contains("mycima-my.com")) return null
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val value = part.substringAfter('=', "")
            if (value.length < 8) continue
            decodeB64ToUrl(value)?.let { return it }
        }
        return null
    }

    /** True when the URL already points at a media file (last path
     * segment ends in .mp4 / .m3u8, query included): such a target is
     * played directly instead of going through loadExtractor. */
    fun isDirectMedia(url: String): Boolean {
        val last = url.substringAfterLast('/')
        return last.contains(".mp4") || last.contains(".m3u8")
    }

    // ------------------------------------------------------------------
    // Dean Edwards packed JS (okstream JWPlayer pages)
    // ------------------------------------------------------------------

    /** Unpack a Dean Edwards packed eval(...) block, or null when there
     * is none or it cannot be parsed. The packer args (base, count,
     * keys) are read from the page itself - never hardcoded: the live
     * okstream page uses base 36 and 388 keys (verified 2026-11-28,
     * Ebenezer and The Hunchback Soul of Paris); other pages may
     * differ. The standard packer form is:
     *   eval(function(p,a,c,k,e,d){...}('PAYLOAD',BASE,COUNT,'K...'.split('|')))
     * (okstream passes no trailing ,0,{} args). */
    fun unpackPackedJs(html: String): String? {
        val evalAt = html.indexOf("eval(function(p,a,c,k,e,d)")
        if (evalAt < 0) return null
        // The decoder body ends at the first }(' after the eval - the
        // body itself has no }(' in it. If that call does not parse
        // (a variant decoder body), try the next }('.
        var searchFrom = evalAt
        while (true) {
            val callAt = html.indexOf("}('", searchFrom)
            if (callAt < 0) return null
            // "}('" is 3 chars: '}' at callAt, '(' at +1, the opening
            // quote of the payload at +2.
            val parsed = parsePackedCall(html, callAt + 2)
            if (parsed != null) return unpackParsed(parsed)
            searchFrom = callAt + 3
        }
    }

    private data class PackedCall(
        val payload: String,
        val base: Int,
        val count: Int,
        val keys: List<String>
    )

    /** Parse one packed call starting just after "}('": a JS string
     * payload, then ,BASE,COUNT,'KEYS'. Null on any mismatch. */
    private fun parsePackedCall(html: String, start: Int): PackedCall? {
        val payload = readJsString(html, start) ?: return null
        var i = payload.second
        if (i >= html.length || html[i] != ',') return null
        i++
        val baseEnd = html.indexOf(',', i)
        if (baseEnd < 0) return null
        val base = html.substring(i, baseEnd).trim().toIntOrNull() ?: return null
        i = baseEnd + 1
        val countEnd = html.indexOf(',', i)
        if (countEnd < 0) return null
        val count = html.substring(i, countEnd).trim().toIntOrNull() ?: return null
        i = countEnd + 1
        if (i >= html.length || html[i] != '\'') return null
        val keysPart = readJsString(html, i) ?: return null
        if (base !in 2..62 || count <= 0) return null
        return PackedCall(payload.first, base, count, unescapeJs(keysPart.first).split("|"))
    }

    /** The packer loop: while(c--) if(k[c]) p = p.replace(/\b<c in
     * base a>\b/g, k[c]) - indices run count-1 down to 0, empty keys
     * are skipped. The lambda replacement is used so a '$' in a key
     * value is never treated as a group reference. */
    private fun unpackParsed(call: PackedCall): String {
        var p = unescapeJs(call.payload)
        var c = call.count
        while (c > 0) {
            c--
            if (c < call.keys.size && call.keys[c].isNotEmpty()) {
                val key = c.toPackerBase(call.base)
                p = p.replace(Regex("\\b" + Regex.escape(key) + "\\b")) { call.keys[c] }
            }
        }
        return p
    }

    /** Read a single-quoted JS string literal starting at [start]
     * (which must point at the opening quote). Returns (raw content
     * including escapes, index just after the closing quote), or null
     * when the string never closes. */
    private fun readJsString(s: String, start: Int): Pair<String, Int>? {
        if (start >= s.length || s[start] != '\'') return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                sb.append(ch)
                sb.append(s[i + 1])
                i += 2
                continue
            }
            if (ch == '\'') return sb.toString() to (i + 1)
            sb.append(ch)
            i++
        }
        return null
    }

    /** Undo JS string-literal escapes in a payload/keys string:
     * \' -> ' first, then \\ -> \ (in that order). */
    private fun unescapeJs(s: String): String =
        s.replace("\\'", "'").replace("\\\\", "\\")

    /** Number.toString(radix) for the packer: positional conversion
     * with the packer alphabet 0-9a-zA-Z, valid for radix 2..62
     * (the live pages use 36; the full packer variant uses 62). */
    private fun Int.toPackerBase(base: Int): String {
        if (this == 0) return "0"
        val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var n = this
        val sb = StringBuilder()
        while (n > 0) {
            sb.append(digits[n % base])
            n /= base
        }
        return sb.reverse().toString()
    }

    /** First playable file URL in unpacked JWPlayer (or similar) JS:
     * prefers sources:[{file:"..."}], else any https .m3u8/.mp4 URL.
     * The token in the URL expires (a fresh token is issued per page
     * load), so callers must not compare it literally. */
    fun okstreamMediaUrl(unpacked: String): String? {
        val fromSources = Regex("""file\s*:\s*["']([^"']+)["']""")
            .find(unpacked)?.groupValues?.getOrNull(1)
        if (fromSources != null && fromSources.startsWith("http")) return fromSources
        return Regex("""https?://[^\s"\\]+\.(?:m3u8|mp4)(?:[?#][^\s"\\]*)?""")
            .find(unpacked)?.value
    }
}

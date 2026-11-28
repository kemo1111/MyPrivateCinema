package com.example

import java.util.Base64

/**
 * v40: custom server handling for MyCima.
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
 *  - Server 2, vidoneplayer: a base64 blob (63 chars, no padding)
 *    decoding to an okstream.online embed page. That page is packed
 *    JS, not a direct file. Crucially, okstream answers the full
 *    player page (9,418 bytes) with NO Referer header, but answers
 *    "Video embed restricted for this domain" (38 bytes) when ANY
 *    Referer is sent - including mycima.house. So it must be handed
 *    to loadExtractor with referer = null, never with the detail URL.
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

    /** Decode a vidoneplayer= base64 blob (padding-tolerant: the live
     * value is 63 chars with no '='). Returns the embed URL, or null. */
    fun vidoneTarget(url: String): String? {
        val blob = Regex("""vidoneplayer=([A-Za-z0-9+/=_-]+)""").find(url)?.groupValues?.getOrNull(1)
            ?: return null
        return try {
            val padded = blob + "=".repeat((4 - blob.length % 4) % 4)
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8).trim()
            decoded.takeIf { it.startsWith("http") }
        } catch (_: Exception) {
            null
        }
    }
}

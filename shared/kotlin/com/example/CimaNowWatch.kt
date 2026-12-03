package com.example

import java.util.Base64
import org.jsoup.Jsoup

/**
 * v1: watch-page decryption + server extraction for Cima Now.
 *
 * How a film actually plays on cimanow.cc (verified 2026-11-28
 * against a real July 2026 browser session, and live against the
 * freex timer page the same day):
 *
 *  1. The detail page's "شاهد وحمل الان" button is a freex2line
 *     shortlink: rm.freex2line.online/loadon/?link=<base64>, whose
 *     value decodes to <detail-url>watching/ (live value, film
 *     حليمو 2017).
 *  2. loadon -> redirectingfree -> /2020/02/blog-post.html/ shows a
 *     10-second countdown, then a "مشاهدة وتحميل" button whose
 *     <a id="downloadbtn"> carries data-request-id and
 *     data-turnstile-cdata: the link is only revealed after a
 *     Cloudflare Turnstile captcha (SITE_KEY
 *     0x4AAAAAAFkYRL2ky4jDsK1G, ACTION get_link) is solved in a
 *     real browser. A plain HTTP client cannot solve Turnstile, so
 *     the provider tries the direct path below and fails gracefully
 *     when the gate demands the token.
 *  3. The watch page (<slug>/watching/?token=...) is an ENCRYPTED
 *     HTML document (~3 MB). It must be decrypted client-side; the
 *     decrypted page holds the real server list:
 *         <ul class="tabcontent active" id="watch">
 *           <li data-index="00" data-id="136125">Cima Now</li>
 *           <li data-index="66" data-id="136125">Upnshare</li>
 *           <li data-index="32" data-id="136125">Filemoon</li>
 *           <li data-index="7"  data-id="136125">OK</li>
 *           <li data-index="30" data-id="136125" class="active">VK</li>
 *           <li data-index="12" data-id="136125">Uqload</li>
 *           <li aria-label="embed"><iframe src="https://vkvideo.ru/...">
 *         </ul>
 *     (6 servers for the July 2026 episode "تحت السن الحلقة 1".)
 *  4. Each server is fetched by AJAX:
 *         /wp-content/themes/Cima%20Now%20New/core.php
 *             ?action=switch&index=<N>&id=<postId>
 *     which returns a bare <iframe src="..."> for that server
 *     (verified: 12 -> uqload.is, 66 -> cimanow.upns.online,
 *     32 -> bysetayico.com, 7 -> ok.ru). The iframe src then goes
 *     to loadExtractor (or is played directly when it is already a
 *     media file).
 *
 * Decryption formats (the site rotates them, sometimes hourly):
 *  - Legacy (verified working on the real July watch page: _oArr
 *    key 118792, var _1a785, 3,042,470 bytes in -> 334,234 chars
 *    out, containing the ul#watch above): key = sum(_oArr), or
 *    _dk1 - _dk2. The encrypted variable is a '@'-joined list of
 *    base64 segments; each segment decodes to digits, int(digits)
 *    XOR key gives one UTF-8 byte of the original page.
 *  - AtobConfig (documented 2026-07-04): var _cfg =
 *    atob('...').split(',') -> [25000, 68000, 2740, 35, 16f8e9];
 *    key = cfg[0] + (parseInt(cfg[4], 16) % cfg[1]) = 34513;
 *    payload = _<arr>.join('') split by '*'; per chunk: base64 ->
 *    split '-' -> parseInt(part[1], 35) -> (n - 2740) XOR key.
 *    Verified by round-trip in Python simulation (key 34513).
 *
 * This object is pure string parsing (no network, unit-testable).
 * It never executes the page's JavaScript: the page's own scripts
 * hook DOMParser/querySelectorAll and serve a decoy when they
 * detect tampering, so executing them is both unnecessary and
 * self-defeating. The decryption here is plain arithmetic on the
 * raw HTML the server sent.
 */
object CimaNowWatch {

    data class Server(val index: String, val postId: String, val name: String)

    /** The freex ?link= base64 value decodes to the watching URL. */
    fun watchingUrlFromFreex(freexUrl: String): String? {
        return try {
            val blob = Regex("""[?&]link=([A-Za-z0-9+/=_-]+)""").find(freexUrl)?.groupValues?.getOrNull(1)
                ?: return null
            val norm = blob.replace('-', '+').replace('_', '/')
            val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8).trim()
            decoded.takeIf { it.startsWith("http") && it.contains("/watching/") }
        } catch (_: Exception) {
            null
        }
    }

    /** Direct watching URL for a detail/episode page (detail URL
     * always ends with '/'): <detail-url>watching/. The token is
     * normally required, so this is a best-effort attempt only. */
    fun watchingUrl(detailUrl: String): String {
        val base = if (detailUrl.endsWith("/")) detailUrl else "$detailUrl/"
        return base + "watching/"
    }

    private fun decodeB64ToString(blob: String): String? {
        return try {
            val norm = blob.replace('-', '+').replace('_', '/')
            val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /** Legacy format: key from _oArr (sum) or _dk1 - _dk2; the
     * encrypted variable is the first var _xxxxx whose value
     * contains '@'. Returns the decrypted page, or null. */
    fun decryptLegacy(html: String): String? {
        val key = Regex("""var\s+_oArr\s*=\s*\[([\d,\s]+)\]""").find(html)
            ?.groupValues?.getOrNull(1)
            ?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.sum()
            ?: run {
                val dk1 = Regex("""var\s+_dk1\s*=\s*(\d+);""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
                val dk2 = Regex("""var\s+_dk2\s*=\s*(\d+);""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (dk1 != null && dk2 != null) dk1 - dk2 else return null
            }
        val varMatch = Regex("""var\s+(_[a-zA-Z0-9]{5})\s*=\s*(.*?);""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html)
            .firstOrNull { "@" in it.groupValues[2] }
            ?: return null
        val rawVal = varMatch.groupValues[2]
        val stringContent = Regex("""'([^']*)'""").findAll(rawVal)
            .joinToString("") { it.groupValues[1] }
        val bytes = mutableListOf<Byte>()
        val codePoints = mutableListOf<Int>()
        var sawLarge = false
        for (part in stringContent.split("@")) {
            if (part.isBlank()) continue
            val decoded = try {
                String(Base64.getDecoder().decode(part), Charsets.ISO_8859_1)
            } catch (_: Exception) {
                continue
            }
            val digits = decoded.filter { it.isDigit() }
            if (digits.isEmpty()) continue
            val num = try { digits.toInt() } catch (_: Exception) { continue }
            val value = num xor key
            if (value in 0..255) {
                bytes.add(value.toByte())
                codePoints.add(value)
            } else if (value > 0) {
                sawLarge = true
                codePoints.add(value)
            }
        }
        if (bytes.isEmpty() && codePoints.isEmpty()) return null
        // The site encrypts UTF-8 bytes (all values 0..255): decode
        // them as UTF-8. If some values are real code points instead,
        // fall back to building the string from code points.
        return if (!sawLarge) {
            String(bytes.toByteArray(), Charsets.UTF_8)
        } else {
            buildString {
                for (cp in codePoints) {
                    if (cp in 0..0x10FFFF) append(String(Character.toChars(cp)))
                }
            }
        }
    }

    /** AtobConfig format (2026-07-04): _cfg = atob('...').split(',')
     * with 5 fields [add, mod, sub, base, hex]. Returns the
     * decrypted page, or null when the page is not this format. */
    fun decryptAtobConfig(html: String): String? {
        val cfgB64 = Regex("""var\s+_cfg\s*=\s*atob\('([^']+)'\)\.split\(','\)""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val cfg = decodeB64ToString(cfgB64)?.split(",") ?: return null
        if (cfg.size < 5) return null
        val add = cfg[0].trim().toIntOrNull() ?: return null
        val mod = cfg[1].trim().toIntOrNull() ?: return null
        val sub = cfg[2].trim().toIntOrNull() ?: return null
        val base = cfg[3].trim().toIntOrNull() ?: return null
        val hex = cfg[4].trim().toIntOrNull(16) ?: return null
        if (base !in 2..36 || mod == 0) return null
        val key = add + (hex % mod)
        // Payload array: var _pLoad = _<name>.join('') - the array
        // name rotates, so read it from the page.
        val arrName = Regex("""var\s+_pLoad\s*=\s*_([A-Za-z0-9_]+)\.join\(''\)""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val arrBody = Regex("""var\s+_$arrName\s*=\s*\[(.*?)\];""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val payload = Regex("""'([^']*)'""").findAll(arrBody)
            .joinToString("") { it.groupValues[1] }
        if (payload.isBlank()) return null
        val out = StringBuilder()
        for (chunk in payload.split("*")) {
            if (chunk.isBlank()) continue
            val decoded = decodeB64ToString(chunk) ?: continue
            val parts = decoded.split("-")
            if (parts.size < 2) continue
            val n = parts[1].trim().toIntOrNull(base) ?: continue
            val cp = (n - sub) xor key
            if (cp in 0..0x10FFFF) out.append(String(Character.toChars(cp)))
        }
        return out.toString().takeIf { it.isNotBlank() }
    }

    /** Try every known decryption format, in order. Null when the
     * page is not an encrypted watch page at all (plain HTML, the
     * Cloudflare challenge, or the "ستوب! المخرج عايز كدة" block
     * page the site serves to datacenter/VPN IPs). */
    fun decryptWatchPage(html: String): String? {
        if (html.contains("Just a moment") || html.contains("ستوب!") ||
            html.contains("المخرج عايز كدة") || html.length < 1000
        ) return null
        return decryptAtobConfig(html) ?: decryptLegacy(html)
    }

    /** Servers from a decrypted watch page: <ul id="watch"> li
     * elements with data-index + data-id. Empty when the page has
     * no server list (e.g. the decoy page, which only has an empty
     * <div id="watch">). */
    fun servers(decryptedHtml: String): List<Server> {
        return try {
            val doc = Jsoup.parse(decryptedHtml)
            doc.select("ul#watch li[data-index][data-id]").mapNotNull {
                val index = it.attr("data-index").trim()
                val id = it.attr("data-id").trim()
                val name = it.text().trim()
                if (index.isBlank() || id.isBlank()) null else Server(index, id, name)
            }.distinctBy { it.index }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** The default embed already on the decrypted watch page
     * (li[aria-label=embed] iframe) - the server the page had
     * selected when it was served. Null when absent. */
    fun defaultEmbed(decryptedHtml: String): String? {
        return try {
            val doc = Jsoup.parse(decryptedHtml)
            doc.selectFirst("ul#watch li[aria-label=embed] iframe")?.attr("src")
                ?.trim()?.takeIf { it.isNotBlank() }
                ?.let { if (it.startsWith("//")) "https:$it" else it }
        } catch (_: Exception) {
            null
        }
    }

    /** The core.php switch URL for one server (relative to the
     * site root). The response is a bare <iframe src="...">. */
    fun switchUrl(mainUrl: String, server: Server): String =
        "$mainUrl/wp-content/themes/Cima%20Now%20New/core.php" +
            "?action=switch&index=${server.index}&id=${server.postId}"

    /** The iframe src inside a core.php?action=switch response.
     * Null when the response is not an iframe (blocked/empty). */
    fun iframeFromSwitch(html: String): String? {
        return try {
            val src = Jsoup.parse(html).selectFirst("iframe[src]")?.attr("src")?.trim()
                ?: return null
            if (src.isBlank()) null
            else if (src.startsWith("//")) "https:$src"
            else src
        } catch (_: Exception) {
            null
        }
    }

    /** True when the URL already points at a media file. */
    fun isDirectMedia(url: String): Boolean {
        val last = url.substringAfterLast('/')
        return last.contains(".mp4") || last.contains(".m3u8")
    }

    // ------------------------------------------------------------------
    // v45 fallback REMOVED in v3 (verified dead 2026-12-03):
    // /wp-json/wp/v2/posts answers 403 with the "ستوب! المخرج عايز كدة"
    // block page for everyone (browser included), and
    // core.php?action=switch 403s without a per-session signature
    // (_chk/st) that only the watch page's own scripts can compute.
    // The v3 replacement is the WebView harvest in CimaNowWebView.
    // ------------------------------------------------------------------

    /** The freex shortlink behind the detail page's "شاهد وحمل الان"
     * button (rm.freex2line.online/loadon/?link=<base64>). Null when
     * the page has none. */
    fun freexLink(html: String): String? {
        val m = Regex("""https?://rm\.freex2line\.online/loadon/\?link=[A-Za-z0-9+/=_\-]+""").find(html)
            ?: Regex("""rm\.freex2line\.online/loadon/\?link=[A-Za-z0-9+/=_\-]+""").find(html)
        return m?.value?.let { if (it.startsWith("http")) it else "https://$it" }
    }

    /** Display name for an embed/media URL, from its host. */
    fun hostName(url: String): String {
        val host = try {
            java.net.URI(url).host?.lowercase() ?: ""
        } catch (_: Exception) {
            ""
        }
        return when {
            host.contains("vk.com") || host.contains("vkvideo") -> "VK"
            host.contains("ok.ru") -> "OK"
            host.contains("uqload") -> "Uqload"
            host.contains("upns.online") -> "UpnShare"
            host.contains("cimanowtv.com") -> "Cima Now"
            host.contains("filemoon") -> "Filemoon"
            host.isBlank() -> "Cima Now"
            else -> host.substringBeforeLast('.').substringAfterLast('.')
                .replaceFirstChar { it.uppercase() }
        }
    }
}

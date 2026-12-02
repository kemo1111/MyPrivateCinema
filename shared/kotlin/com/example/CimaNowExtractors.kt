package com.example

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.ByseSX
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink

/** Byse-family player used by some Cima Now servers (same player as the built-in Byse extractors). */
class CimaNowByse : ByseSX() {
    override val name = "Byse"
    override val mainUrl = "https://bysetayico.com"
}

/**
 * Cima Now's own player on cimanow.upns.online. The embed url carries the file id after '#'.
 * The player asks the site's resolve api for the real stream link (JSON with a "url" field)
 * and then sends the browser there. This extractor does the same request without a browser.
 */
class CimaNowUpns : ExtractorApi() {
    override val name = "UpnShare"
    override val mainUrl = "https://cimanow.upns.online"
    override val requiresReferer = true

    private val urlField = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"")

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val file1 = url.substringAfter('#', "").trim()
        if (file1.isEmpty()) return
        val api = mainUrl + "/api/public/resolve?file1=" + java.net.URLEncoder.encode(file1, "UTF-8")
        val body = runCatching {
            app.get(api, headers = mapOf("Referer" to url), timeout = 15L).text
        }.getOrNull() ?: return
        val resolved = urlField.find(body)?.groupValues?.get(1)?.replace("\\/", "/")?.trim() ?: return
        if (!resolved.startsWith("http")) return
        when {
            resolved.contains(".m3u8") -> {
                val links = runCatching { M3u8Helper.generateM3u8(name, resolved, referer = url) }.getOrNull()
                if (!links.isNullOrEmpty()) {
                    links.forEach(callback)
                } else {
                    callback(newExtractorLink(name, name, resolved, ExtractorLinkType.M3U8) {
                        this.referer = url
                        this.quality = Qualities.Unknown.value
                    })
                }
            }
            resolved.contains(".mp4") -> {
                callback(newExtractorLink(name, name, resolved, ExtractorLinkType.VIDEO) {
                    this.referer = url
                    this.quality = Qualities.Unknown.value
                })
            }
            !resolved.contains("cimanow.upns.online") -> {
                loadExtractor(resolved, url, subtitleCallback, callback)
            }
        }
    }
}

/**
 * Last resort for an embed page that no extractor could read: looks for an HLS
 * playlist (plain or packed javascript) or a direct mp4 file in the page itself.
 */
object CimaNowPageScan {
    private val mp4 = Regex("(?:file|src)\\s*:\\s*[\"'](https?://[^\"'\\s]+\\.mp4[^\"'\\s]*)[\"']")

    suspend fun scan(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val html = runCatching {
            app.get(url, headers = mapOf("Referer" to referer), timeout = 15L).text
        }.getOrNull() ?: return
        val m3u8 = CimamixHls.findM3u8(html)
        if (m3u8 != null) {
            val links = runCatching { M3u8Helper.generateM3u8("Cima Now", m3u8, referer = url) }.getOrNull()
            if (!links.isNullOrEmpty()) {
                links.forEach(callback)
            } else {
                callback(newExtractorLink("Cima Now", "Cima Now", m3u8, ExtractorLinkType.M3U8) {
                    this.referer = url
                    this.quality = Qualities.Unknown.value
                })
            }
            return
        }
        val direct = mp4.find(html)?.groupValues?.get(1) ?: return
        callback(newExtractorLink("Cima Now", "Cima Now", direct, ExtractorLinkType.VIDEO) {
            this.referer = url
            this.quality = Qualities.Unknown.value
        })
    }
}

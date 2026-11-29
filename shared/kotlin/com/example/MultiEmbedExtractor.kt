package com.example

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * Live findings (2026-11-29): multiembed.mov/directstream.php now answers 404. The working entry is
 * https://multiembed.mov/?video_id={tmdb}&tmdb=1 (TV adds &s=&e=), which 302s to
 * streamingnow.mov/?play=... . That page is gated by an invisible Cloudflare Turnstile token and
 * obfuscated script data, so plain HTTP cannot get past it. The extractor normalises the url,
 * tries a cheap scan of the fetched page, then falls back to the WebView sniffer.
 */
object MultiEmbedParse {
    data class Target(val id: String, val tmdb: Boolean, val season: Int?, val episode: Int?)

    fun target(url: String): Target? {
        val query = url.substringAfter('?', "")
        if (query.isBlank()) return null
        fun q(name: String) = Regex("""(?:^|&)$name=([^&#]+)""").find(query)?.groupValues?.get(1)
        val id = q("video_id") ?: return null
        val s = q("s")?.toIntOrNull()
        val e = q("e")?.toIntOrNull()
        return Target(id, q("tmdb") == "1", if (s != null && e != null) s else null, if (s != null && e != null) e else null)
    }

    fun startUrl(origin: String, t: Target): String {
        val sb = StringBuilder("$origin/?video_id=${t.id}")
        if (t.tmdb) sb.append("&tmdb=1")
        if (t.season != null && t.episode != null) sb.append("&s=${t.season}&e=${t.episode}")
        return sb.toString()
    }

    /** True when the page is the Turnstile gate, so scanning it for media is pointless. */
    fun isGate(html: String) = html.contains("challenges.cloudflare.com/turnstile", true)
}

class MultiEmbed : ExtractorApi() {
    override val name = "MultiEmbed"
    override val mainUrl = "https://multiembed.mov"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val target = MultiEmbedParse.target(url) ?: return
        val start = MultiEmbedParse.startUrl(mainUrl, target)
        val resp = runCatching {
            app.get(start, headers = mapOf("Referer" to (referer ?: "$mainUrl/")), timeout = 15L)
        }.getOrNull()
        val finalUrl = resp?.url ?: start
        val text = resp?.text
        if (text != null && !MultiEmbedParse.isGate(text)) {
            val hdrs = mapOf("Referer" to finalUrl)
            for (u in VidSrcParse.scanMedia(text).take(4)) {
                if (!HlsProbe.passes(u, hdrs)) continue
                val hls = u.contains(".m3u8", true)
                callback(newExtractorLink(name, name, u, if (hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {
                    this.referer = finalUrl
                    this.quality = Qualities.Unknown.value
                    this.headers = hdrs
                })
                return
            }
        }
        runCatching { WebEmbedResolver.sniff(name, name, start, referer ?: "$mainUrl/", callback, 40_000L) }
    }
}

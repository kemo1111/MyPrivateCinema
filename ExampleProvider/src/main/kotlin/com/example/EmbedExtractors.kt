package com.example

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

/** 2Embed: own HTTP chain (page -> swish -> 2vcdn -> unpack -> hls), WebView sniff as fallback. */
class TwoEmbedExtractor : ExtractorApi() {
    override val name = "2Embed"
    override val mainUrl = "https://www.2embed.cc"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        var any = false
        runCatching {
            val ref = referer ?: mainUrl
            val page = app.get(url, headers = mapOf("Referer" to ref), timeout = 15L).text
            val dataSrc = CimaClubParser.twoEmbedDataSrc(page) ?: return@runCatching
            val swish = app.get(dataSrc, headers = mapOf("Referer" to url), timeout = 15L).text
            val playerUrl = CimaClubParser.swishPlayerUrl(swish) ?: return@runCatching
            val html = app.get(playerUrl, headers = mapOf("Referer" to dataSrc), timeout = 15L).text
            val unpacked = MyCimaServers.unpackPackedJs(html) ?: return@runCatching
            val hdrs = mapOf("Referer" to playerUrl)
            for ((key, link) in CimaClubParser.vcdnLinks(unpacked)) {
                if (!HlsProbe.passes(link, hdrs)) continue
                callback(newExtractorLink(name, "2vcdn $key", link, ExtractorLinkType.M3U8) {
                    this.referer = playerUrl
                    this.quality = Qualities.Unknown.value
                })
                any = true
            }
        }
        if (!any) WebEmbedResolver.sniff(name, "web $name", url, referer ?: mainUrl, callback)
    }
}

/** Hosts whose players are encrypted or token/WASM based: WebView sniff first (probe-checked). */
open class WebFirstExtractor(override val name: String, override val mainUrl: String) : ExtractorApi() {
    override val requiresReferer = true
    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        WebEmbedResolver.sniff(name, "web $name", url, referer ?: mainUrl, callback)
    }
}

class VidLinkExtractor : WebFirstExtractor("VidLink", "https://vidlink.pro")
class VideasyExtractor : WebFirstExtractor("Videasy", "https://player.videasy.net")
class SmashyStreamExtractor : WebFirstExtractor("SmashyStream", "https://embed.smashystream.com")

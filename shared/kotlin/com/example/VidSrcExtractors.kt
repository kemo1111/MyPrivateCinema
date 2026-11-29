package com.example

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI
import java.net.URLEncoder

/**
 * Pure parsing for the VidSrc family and MultiEmbed. No network, so it is tested from saved pages.
 *
 * Live findings (2026-11-29): vidsrc.to and vidsrc.me no longer serve the old
 * /ajax/embed + F2Cloud chain. vidsrc.to returns an iframe to vidsrc.sh, and vidsrc.me redirects
 * there. vidsrc.buzz still serves the player itself: the embed page carries a `var Q = {...}`
 * object (type, id, s, e, t token and an ssr.servers list), and /pl/api.php?a=play&ref=..&t=..
 * returns {"url":..., "type":"hls"|"mp4"} for each server. So every vidsrc host resolves
 * through vidsrc.buzz using the tmdb id and season/episode from the original URL.
 */
object VidSrcParse {
    private val mapper = ObjectMapper()

    data class Target(val type: String, val id: String, val season: Int?, val episode: Int?)
    data class Server(val ref: String, val name: String)
    data class Play(val url: String, val isHls: Boolean)

    /** movie/tv, tmdb or imdb id, season and episode from any vidsrc-style embed url. */
    fun target(url: String): Target? {
        val m = Regex("""/embed/(movie|tv)(?:/([^/?#]+))?(?:/(\d+)/(\d+))?""", RegexOption.IGNORE_CASE).find(url) ?: return null
        val type = m.groupValues[1].lowercase()
        val query = url.substringAfter('?', "")
        fun q(name: String) = Regex("""(?:^|&)$name=([^&#]+)""").find(query)?.groupValues?.get(1)
        val id = m.groupValues[2].ifBlank { q("tmdb") ?: q("imdb") ?: q("id") } ?: return null
        if (id.isBlank()) return null
        if (type == "movie") return Target("movie", id, null, null)
        val s = m.groupValues[3].toIntOrNull() ?: q("season")?.toIntOrNull() ?: q("s")?.toIntOrNull() ?: return null
        val e = m.groupValues[4].toIntOrNull() ?: q("episode")?.toIntOrNull() ?: q("e")?.toIntOrNull() ?: return null
        return Target("tv", id, s, e)
    }

    fun embedUrl(origin: String, t: Target): String =
        if (t.type == "movie") "$origin/embed/movie/${t.id}" else "$origin/embed/tv/${t.id}/${t.season}/${t.episode}"

    /** The `var Q = {...}` object from a vidsrc.buzz embed page (brace matched, string aware). */
    fun qObject(html: String): JsonNode? {
        val at = Regex("""var\s+Q\s*=\s*\{""").find(html) ?: return null
        val start = at.range.last
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        while (i < html.length) {
            val c = html[i]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return runCatching { mapper.readTree(html.substring(start, i + 1)) }.getOrNull() }
            }
            i++
        }
        return null
    }

    /** Query string for api.php?a=sources, taken from Q like the player does. */
    fun sourcesQuery(q: JsonNode): String? {
        val type = q.path("type").asText("")
        val id = q.path("id").asText("")
        val t = q.path("t").asText("")
        if (type.isBlank() || id.isBlank() || t.isBlank()) return null
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "type=${enc(type)}&id=${enc(id)}&s=${q.path("s").asInt(0)}&e=${q.path("e").asInt(0)}&t=${enc(t)}"
    }

    fun token(q: JsonNode): String? = q.path("t").asText("").ifBlank { null }

    /** Servers from Q.ssr.servers, or from an a=sources response ({"status":"ok","servers":[...]}). */
    fun servers(node: JsonNode?): List<Server> {
        val arr = node?.let { if (it.has("ssr") && it.path("ssr").has("servers")) it.path("ssr").path("servers") else it.path("servers") }
        if (arr == null || !arr.isArray) return emptyList()
        return arr.mapNotNull { s ->
            val ref = s.path("ref").asText("")
            if (ref.isBlank()) null else Server(ref, s.path("name").asText("").removePrefix("Server ").ifBlank { "Server" })
        }
    }

    fun servers(json: String): List<Server> = servers(runCatching { mapper.readTree(json) }.getOrNull())

    fun playUrl(origin: String, ref: String, token: String): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "$origin/pl/api.php?a=play&ref=${enc(ref)}&t=${enc(token)}"
    }

    fun sourcesUrl(origin: String, query: String) = "$origin/pl/api.php?a=sources&$query"

    /** {"url":"/_stream?id=..","type":"hls"} or an absolute mp4 url. Relative urls resolve against the origin. */
    fun parsePlay(json: String, origin: String): Play? {
        val n = runCatching { mapper.readTree(json) }.getOrNull() ?: return null
        val raw = n.path("url").asText("").trim()
        if (raw.isBlank()) return null
        val abs = runCatching { URI("$origin/pl/").resolve(raw).toString() }.getOrNull() ?: return null
        if (!abs.startsWith("http")) return null
        val hls = n.path("type").asText("").equals("hls", true) || abs.contains(".m3u8", true) || abs.contains("/_stream")
        return Play(abs, hls)
    }

    private val MEDIA_URL = Regex("""https?:(?:\\?/){2}[^\s"'<>\\]+(?:\\?/[^\s"'<>\\]+)*?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)

    /** Lenient scan for .m3u8 / .mp4 urls in any text or JSON (handles \/ escaping). Deduplicated. */
    fun scanMedia(text: String): List<String> =
        MEDIA_URL.findAll(text).map { it.value.replace("\\/", "/") }.distinct().toList()
}

/** Resolves a VidSrc-family embed through vidsrc.buzz (see VidSrcParse for why). */
open class VidSrc : ExtractorApi() {
    override val name = "VidSrc"
    override val mainUrl = "https://vidsrc.buzz"
    override val requiresReferer = false

    private val buzz = "https://vidsrc.buzz"
    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val target = VidSrcParse.target(url) ?: return
        val embed = VidSrcParse.embedUrl(buzz, target)
        val headers = mapOf("User-Agent" to ua, "Referer" to (referer ?: "$buzz/"))
        val html = runCatching { app.get(embed, headers = headers, timeout = 15L).text }.getOrNull()
        val q = html?.let { VidSrcParse.qObject(it) }
        var emitted = 0
        if (q != null) {
            var servers = VidSrcParse.servers(q)
            val token = VidSrcParse.token(q)
            if (servers.isEmpty()) {
                servers = VidSrcParse.sourcesQuery(q)?.let { qs ->
                    runCatching { app.get(VidSrcParse.sourcesUrl(buzz, qs), headers = headers, timeout = 15L).text }.getOrNull()
                }?.let { VidSrcParse.servers(it) }.orEmpty()
            }
            if (token != null) {
                for (s in servers.take(6)) {
                    val body = runCatching {
                        app.get(VidSrcParse.playUrl(buzz, s.ref, token), headers = headers, timeout = 15L).text
                    }.getOrNull() ?: continue
                    val play = VidSrcParse.parsePlay(body, buzz) ?: continue
                    emitted += emit(s.name, play.url, play.isHls, embed, callback)
                }
            }
        }
        if (emitted == 0 && html != null) {
            // Lenient fallback: any media url the page itself mentions.
            for (u in VidSrcParse.scanMedia(html).take(4)) {
                emitted += emit("Direct", u, u.contains(".m3u8", true), embed, callback)
            }
        }
        if (emitted == 0) {
            runCatching { WebEmbedResolver.sniff(name, name, embed, "$buzz/", callback) }
        }
    }

    private suspend fun emit(label: String, link: String, hls: Boolean, embed: String, callback: (ExtractorLink) -> Unit): Int {
        val hdrs = mapOf("Referer" to "$buzz/", "User-Agent" to ua)
        if (!HlsProbe.passes(link, hdrs)) return 0
        callback(newExtractorLink(name, "$name $label", link, if (hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {
            this.referer = "$buzz/"
            this.quality = Qualities.Unknown.value
            this.headers = hdrs
        })
        return 1
    }
}

class VidSrcTo : VidSrc() { override val mainUrl = "https://vidsrc.to" }
class VidSrcMe : VidSrc() { override val mainUrl = "https://vidsrc.me" }
class VidSrcBuzz : VidSrc() { override val mainUrl = "https://vidsrc.buzz" }

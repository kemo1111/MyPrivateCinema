package com.example

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Playability probe: only links that pass are handed to the player (no fake servers). */
object HlsProbe {
    private val BAD_CT_RE = Regex("""^\s*(text/(html|plain)|application/json)""", RegexOption.IGNORE_CASE)

    fun isPlaylist(text: String) =
        text.trimStart { it.isWhitespace() || it == '\uFEFF' }.startsWith("#EXTM3U")

    /** An HTML/JSON body on a media URL is a challenge or error page, not media. */
    fun isBadContentType(contentType: String?) = BAD_CT_RE.containsMatchIn(contentType.orEmpty())

    /** First variant or segment URI line, resolved against the playlist url (the final one after redirects). */
    fun firstUri(text: String, base: String): String? {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        return base.toHttpUrlOrNull()?.resolve(line)?.toString()
            ?: runCatching { java.net.URI(base).resolve(line).toString() }.getOrNull()
    }

    fun isMasterPlaylist(text: String) = text.contains("#EXT-X-STREAM-INF")
    fun hasSegments(text: String) = text.contains("#EXTINF")

    /** Range probe; the response is always closed. Falls back to a plain GET when the server rejects tiny ranges. */
    private suspend fun probeReachable(url: String, headers: Map<String, String>, timeoutSec: Long): Boolean {
        val r = app.get(url, headers = headers + ("Range" to "bytes=0-1"), timeout = timeoutSec)
        val (code, ct) = r.okhttpResponse.use { it.code to it.header("Content-Type").orEmpty() }
        if (code == 200 || code == 206) return !isBadContentType(ct)
        if (code == 416 || code == 501) {
            val r2 = app.get(url, headers = headers, timeout = timeoutSec)
            return r2.okhttpResponse.use { it.code in 200..299 && !isBadContentType(it.header("Content-Type")) }
        }
        return false
    }

    suspend fun passes(url: String, headers: Map<String, String>, timeoutMs: Long = 8_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        // One shared budget: each step gets what is left (2..7 s), not a fresh 7 s.
        fun stepSec(): Long = ((deadline - System.currentTimeMillis()) / 1000L).coerceIn(2L, 7L)
        return withTimeoutOrNull(timeoutMs) {
            try {
                if (WebEmbedResolver.mediaKind(url) == "mpd") {
                    val r = app.get(url, headers = headers, timeout = stepSec())
                    return@withTimeoutOrNull r.code in 200..299 && r.text.contains("<MPD", ignoreCase = true)
                }
                if (WebEmbedResolver.mediaKind(url) != "m3u8") {
                    return@withTimeoutOrNull probeReachable(url, headers, stepSec())
                }
                var resp = app.get(url, headers = headers, timeout = stepSec())
                if (resp.code !in 200..299) return@withTimeoutOrNull false
                var cur = resp.okhttpResponse.request.url.toString()
                var text = resp.text
                if (!isPlaylist(text)) return@withTimeoutOrNull false
                if (isMasterPlaylist(text)) {
                    val next = firstUri(text, cur) ?: return@withTimeoutOrNull false
                    resp = app.get(next, headers = headers, timeout = stepSec())
                    if (resp.code !in 200..299) return@withTimeoutOrNull false
                    cur = resp.okhttpResponse.request.url.toString()
                    text = resp.text
                    if (!isPlaylist(text)) return@withTimeoutOrNull false
                }
                if (!hasSegments(text)) return@withTimeoutOrNull false
                val seg = firstUri(text, cur) ?: return@withTimeoutOrNull false
                probeReachable(seg, headers, stepSec())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
        } ?: false
    }
}

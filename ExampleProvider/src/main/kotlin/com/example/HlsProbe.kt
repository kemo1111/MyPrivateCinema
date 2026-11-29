package com.example

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.withTimeoutOrNull

/** Playability probe: only links that pass are handed to the player (no fake servers). */
object HlsProbe {
    fun isPlaylist(text: String) = text.trimStart().startsWith("#EXTM3U")

    /** First variant or segment URI line, resolved against the playlist url. */
    fun firstUri(text: String, base: String): String? {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        return runCatching { java.net.URI(base).resolve(line).toString() }.getOrNull()
    }

    fun isMasterPlaylist(text: String) = text.contains("#EXT-X-STREAM-INF")
    fun hasSegments(text: String) = text.contains("#EXTINF")

    suspend fun passes(url: String, headers: Map<String, String>, timeoutMs: Long = 8_000L): Boolean =
        withTimeoutOrNull(timeoutMs) {
            runCatching {
                if (!url.contains(".m3u8", ignoreCase = true)) {
                    val r = app.get(url, headers = headers + ("Range" to "bytes=0-1"), timeout = 7L)
                    return@runCatching r.code == 200 || r.code == 206
                }
                var cur = url
                var text = app.get(cur, headers = headers, timeout = 7L).text
                if (!isPlaylist(text)) return@runCatching false
                if (isMasterPlaylist(text)) {
                    cur = firstUri(text, cur) ?: return@runCatching false
                    text = app.get(cur, headers = headers, timeout = 7L).text
                    if (!isPlaylist(text)) return@runCatching false
                }
                if (!hasSegments(text)) return@runCatching false
                val seg = firstUri(text, cur) ?: return@runCatching false
                val r = app.get(seg, headers = headers + ("Range" to "bytes=0-1"), timeout = 7L)
                r.code == 200 || r.code == 206
            }.getOrDefault(false)
        } ?: false
}

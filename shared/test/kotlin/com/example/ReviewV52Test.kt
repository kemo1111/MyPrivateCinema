package com.example

import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class ReviewV52Test {
    private fun marker(u: String) = WebEmbedResolver.BRIDGE_MARKER + URLEncoder.encode(u, "UTF-8")

    @Test fun mpdIsMedia() {
        assertTrue(WebEmbedResolver.isMedia("https://a.com/x/manifest.mpd?t=1"))
    }
    @Test fun interceptSkipsJunk() {
        assertFalse(WebEmbedResolver.INTERCEPT.containsMatchIn("https://ads.doubleclick.net/promo.mp4"))
        assertFalse(WebEmbedResolver.INTERCEPT.containsMatchIn("https://a.com/preview.mp4"))
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn("https://a.com/hls/master.m3u8"))
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn("https://a.com/v.mpd"))
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn(marker("https://a.com/hls/master.m3u8?x=1")))
    }
    @Test fun typeFromPathNotQuery() {
        assertEquals("video", WebEmbedResolver.mediaKind("https://a.com/video.mp4?fallback=master.m3u8"))
        assertEquals("m3u8", WebEmbedResolver.mediaKind("https://a.com/master.m3u8?t=1"))
        assertEquals("mpd", WebEmbedResolver.mediaKind("https://a.com/m.mpd"))
    }
    @Test fun headersNormalisedAndConsistent() {
        val h = WebEmbedResolver.buildMediaHeaders(
            mapOf("referer" to "https://frame.x/p", "user-agent" to "UA", "accept" to "*/*"),
            "https://cdn.y/a.m3u8", "https://embed.z/e/1", "https://site/", true
        )
        assertEquals("https://frame.x/p", h["Referer"])
        assertEquals("UA", h["User-Agent"])
        assertEquals("https://embed.z", h["Origin"])
        assertNull(h["Accept"]); assertNull(h["referer"])
    }
    @Test fun blankCallerRefererStaysRefererless() {
        val h = WebEmbedResolver.buildMediaHeaders(emptyMap(), "https://cdn.y/a.m3u8", "https://okstream.online/e/1", "", true)
        assertNull(h["Referer"]); assertNull(h["Origin"])
        val h2 = WebEmbedResolver.buildMediaHeaders(emptyMap(), "https://cdn.y/a.m3u8", "https://embed.z/e/1", "https://site/", false, "a=b")
        assertEquals("https://embed.z/e/1", h2["Referer"]); assertEquals("a=b", h2["Cookie"]); assertNull(h2["Origin"])
    }
    @Test fun bomPlaylistAccepted() {
        assertTrue(HlsProbe.isPlaylist("\uFEFF#EXTM3U\n#EXTINF:1,\na.ts"))
    }
    @Test fun badContentTypes() {
        assertTrue(HlsProbe.isBadContentType("text/html; charset=utf-8"))
        assertTrue(HlsProbe.isBadContentType("application/json"))
        assertFalse(HlsProbe.isBadContentType("video/mp2t"))
        assertFalse(HlsProbe.isBadContentType("application/octet-stream"))
        assertFalse(HlsProbe.isBadContentType(null))
    }
    @Test fun firstUriResolvesAgainstRedirectedBaseAndOddChars() {
        val t = "#EXTM3U\n#EXTINF:6,\nseg0.ts?a=1|2\n"
        assertEquals("https://cdn2.x/p/seg0.ts?a=1|2", HlsProbe.firstUri(t, "https://cdn2.x/p/index.m3u8"))
        assertEquals("https://other.cdn/s.ts", HlsProbe.firstUri("#EXTM3U\n#EXTINF:1,\nhttps://other.cdn/s.ts", "https://a.com/i.m3u8"))
    }
    @Test fun unwrapIgnoresTrailingParams() {
        assertEquals("https://a.com/a.m3u8", WebEmbedResolver.unwrapBridge(marker("https://a.com/a.m3u8") + "&junk=1"))
    }
}

class NeonV53Test {
    private fun marker(u: String) = WebEmbedResolver.BRIDGE_MARKER + java.net.URLEncoder.encode(u, "UTF-8")
    @Test fun junkOnlyInPath() {
        assertTrue(WebEmbedResolver.isMedia("https://cdn.x/hls/master.m3u8?preview=0&token=banner123"))
        assertFalse(WebEmbedResolver.isMedia("https://cdn.x/preview/master.m3u8"))
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn("https://cdn.x/hls/master.m3u8?preview=0"))
        assertFalse(WebEmbedResolver.INTERCEPT.containsMatchIn("https://cdn.x/preview/clip.mp4"))
        assertEquals("https://cdn.x/a.m3u8?t=a+b", WebEmbedResolver.unwrapBridge(marker("https://cdn.x/a.m3u8?t=a+b")))
        assertEquals("https://cdn.x/a.m3u8?preview=0", WebEmbedResolver.unwrapBridge(marker("https://cdn.x/a.m3u8?preview=0")))
    }
}

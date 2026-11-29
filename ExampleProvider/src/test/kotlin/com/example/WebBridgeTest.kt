package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class WebBridgeTest {
    private fun marker(u: String) = WebEmbedResolver.BRIDGE_MARKER + URLEncoder.encode(u, "UTF-8")

    @Test fun bridgeMediaMatcher() {
        assertTrue(WebEmbedResolver.isBridgeMedia("https://a.com/x/master.m3u8?t=1"))
        assertTrue(WebEmbedResolver.isBridgeMedia("https://a.com/x/manifest.mpd"))
        assertTrue(WebEmbedResolver.isBridgeMedia("https://a.com/x/v.mp4"))
        assertFalse(WebEmbedResolver.isBridgeMedia("blob:https://a.com/1234"))
        assertFalse(WebEmbedResolver.isBridgeMedia("https://a.com/ads/x.mp4"))
        assertFalse(WebEmbedResolver.isBridgeMedia("https://a.com/sub.vtt"))
    }

    @Test fun unwrapRoundTrip() {
        val u = "https://cdn.x.net/hls/a/master.m3u8?token=a%20b&e=1"
        assertEquals(u, WebEmbedResolver.unwrapBridge(marker(u)))
        val plain = "https://cdn.x.net/hls/a/master.m3u8"
        assertEquals(plain, WebEmbedResolver.unwrapBridge(marker(plain)))
    }

    @Test fun unwrapRejectsNonMarkerAndJunk() {
        assertNull(WebEmbedResolver.unwrapBridge("https://cdn.x.net/a.m3u8"))
        assertNull(WebEmbedResolver.unwrapBridge(marker("https://x.com/page.html")))
        assertNull(WebEmbedResolver.unwrapBridge(marker("https://x.com/ads/a.mp4")))
    }

    @Test fun interceptMatchesMarkerAndMedia() {
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn(marker("https://a.com/a.mpd")))
        assertTrue(WebEmbedResolver.INTERCEPT.containsMatchIn("https://a.com/a.m3u8?x=1"))
        assertFalse(WebEmbedResolver.INTERCEPT.containsMatchIn("https://a.com/index.html"))
    }

    @Test fun scriptContainsHooks() {
        val s = WebEmbedResolver.BRIDGE_SCRIPT
        assertTrue(s.contains("window.fetch"))
        assertTrue(s.contains("XMLHttpRequest.prototype.open"))
        assertTrue(s.contains(WebEmbedResolver.BRIDGE_MARKER))
    }
}

class OkstreamHostTest {
    @Test fun okstreamAndFastvipAreJsHosts() {
        assertTrue(WebEmbedResolver.isJsEmbedHost("https://okstream.online/embed-7w6w417xxhd"))
        assertTrue(WebEmbedResolver.isJsEmbedHost("https://fastvip.space/e/abc"))
        assertFalse(WebEmbedResolver.isJsEmbedHost("https://mycima-my.com/?edn_player=x"))
    }
}

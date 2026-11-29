package com.example

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebEmbedResolverTest {
    @Test fun mediaUrlsAccepted() {
        assertTrue(WebEmbedResolver.isMedia("https://cdn.example.com/hls/abc/master.m3u8?t=1"))
        assertTrue(WebEmbedResolver.isMedia("https://x.mxcontent.net/v2/a.mp4?s=1"))
    }
    @Test fun junkRejected() {
        assertFalse(WebEmbedResolver.isMedia("https://ads.example.com/ads/clip.mp4"))
        assertFalse(WebEmbedResolver.isMedia("https://cdn.example.com/thumb/preview.mp4"))
        assertFalse(WebEmbedResolver.isMedia("https://cdn.example.com/page.html"))
    }
    @Test fun jsHostsDetected() {
        assertTrue(WebEmbedResolver.isJsEmbedHost("https://vidsrc.sh/embed/movie/1"))
        assertTrue(WebEmbedResolver.isJsEmbedHost("https://player.videasy.net/movie/1"))
        assertFalse(WebEmbedResolver.isJsEmbedHost("https://mixdrop.top/e/abc"))
    }
}

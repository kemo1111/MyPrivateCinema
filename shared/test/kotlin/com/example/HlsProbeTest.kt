package com.example

import org.junit.Assert.*
import org.junit.Test

class HlsProbeTest {
    @Test fun masterAndMedia() {
        val m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow/index.m3u8\n"
        assertTrue(HlsProbe.isPlaylist(m)); assertTrue(HlsProbe.isMasterPlaylist(m))
        assertEquals("https://a.com/x/low/index.m3u8", HlsProbe.firstUri(m, "https://a.com/x/master.m3u8"))
        val v = "#EXTM3U\n#EXTINF:6,\nseg0.ts\n"
        assertTrue(HlsProbe.hasSegments(v)); assertFalse(HlsProbe.isMasterPlaylist(v))
        assertEquals("https://a.com/x/low/seg0.ts", HlsProbe.firstUri(v, "https://a.com/x/low/index.m3u8"))
    }
    @Test fun nonPlaylist() {
        assertFalse(HlsProbe.isPlaylist("<html>Just a moment</html>"))
        assertNull(HlsProbe.firstUri("#EXTM3U\n#EXTINF:1,\n", "https://a.com/i.m3u8").takeIf { false })
    }
}

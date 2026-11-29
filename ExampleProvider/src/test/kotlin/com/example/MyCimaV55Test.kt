package com.example

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class MyCimaV55Test {
    @Test fun yearIsNotEpisodeNumber() {
        assertEquals(2026, MyCimaParser.extractYear("مسلسل X حلقة 3 ( 2026 )"))
        assertEquals(1999, MyCimaParser.extractYear("فيلم Y (1999)"))
        assertNull(MyCimaParser.extractYear("فيلم بدون سنة 7"))
    }
    @Test fun qualityFromLabel() {
        assertEquals(720, MyCimaParser.qualityOf("720p HD تحميل مباشر"))
        assertEquals(1080, MyCimaParser.qualityOf("1080p"))
        assertNull(MyCimaParser.qualityOf("تحميل"))
    }
    @Test fun okstreamPlainPageNotRejected() {
        assertTrue(!MyCimaServers.isOkstreamRestricted("<!-- " + "x".repeat(600) + " --><script>player({file:\"https://a.b/v.m3u8\"})</script>"))
        assertTrue(MyCimaServers.isOkstreamRestricted("<html>blocked</html>"))
    }
    @Test fun mediaUrlSkipsSubtitleAndQuote() {
        val m = MyCimaServers.okstreamMediaUrl("""sources:[{file:"https://x.y/s.vtt"}] src='https://x.y/v.mp4'""")
        assertTrue(m == null || m.endsWith(".mp4"))
    }
}

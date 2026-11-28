package com.example

import org.junit.Assert.*
import org.junit.Test

class MyCimaServersTest {
    private fun doc(n: String) =
        javaClass.getResourceAsStream("/mycima/$n")!!.readBytes().toString(Charsets.UTF_8)

    // Live values from mycima.house, film Ebenezer 2026, 2026-11-28.
    private val ednUrl = "https://mycima-my.com/?edn_player=fvbJFBKrWWi0"
    private val vidoneUrl = "https://mycima-my.com?vidoneplayer=aHR0cHM6Ly9va3N0cmVhbS5vbmxpbmUvZW1iZWQtN3c2dzQxN3h4aGR2Lmh0bWw"
    private val videoUrl = "https://ednlink.cddn.space/watch/%D9%85%D8%B4%D8%A7%D9%87%D8%AF%D8%A9_%D9%81%D9%8A%D9%84%D9%85_Ebenezer_2026_%D9%85%D8%AA%D8%B1%D8%AC%D9%85.mp4"

    @Test fun detection() {
        assertTrue(MyCimaServers.isArtPlayer(ednUrl))
        assertTrue(MyCimaServers.isArtPlayer("https://mycima-my.com/?my_player=ysuZfXLR"))
        assertFalse(MyCimaServers.isArtPlayer(vidoneUrl))
        assertTrue(MyCimaServers.isVidone(vidoneUrl))
        assertFalse(MyCimaServers.isVidone(ednUrl))
        assertTrue(MyCimaServers.isOkstream("https://okstream.online/embed-7w6w417xxhdv.html"))
        assertFalse(MyCimaServers.isOkstream(ednUrl))
    }

    @Test fun ednVideoUrlUnescapes() {
        assertEquals(videoUrl, MyCimaServers.artVideoUrl(doc("edn_player.html")))
        assertEquals(
            "https://link.cddn.space/715d26fe00b881e9b5184746d02c1ded",
            MyCimaServers.artVideoUrl(doc("my_player.html"))
        )
    }

    @Test fun ednLinksCollapseWhenNoVmp4() {
        // Ebenezer's URL has no "v.mp4", so the four quality replaces are
        // no-ops and collapse to the single real link.
        val links = MyCimaServers.artLinks(doc("edn_player.html"))
        assertEquals(1, links.size)
        assertEquals(MyCimaServers.AUTO_QUALITY, links[0].quality)
        assertEquals("auto", links[0].label)
        assertEquals(videoUrl, links[0].url)
    }

    @Test fun myPlayerLinksCollapseToo() {
        val links = MyCimaServers.artLinks(doc("my_player.html"))
        assertEquals(1, links.size)
        assertEquals("https://link.cddn.space/715d26fe00b881e9b5184746d02c1ded", links[0].url)
    }

    @Test fun ednLinksExpandWhenVmp4Present() {
        val html = """<script>const videoUrl = "https://cdn.example.com/watch/movie_v.mp4";</script>"""
        val links = MyCimaServers.artLinks(html)
        assertEquals(5, links.size)
        assertEquals(listOf(0, 1080, 720, 480, 360), links.map { it.quality })
        assertEquals("https://cdn.example.com/watch/movie_v.mp4", links[0].url)
        assertEquals("https://cdn.example.com/watch/movie_1080.mp4", links[1].url)
        assertEquals("https://cdn.example.com/watch/movie_360.mp4", links[4].url)
    }

    @Test fun ednLinksM3u8IsSingle() {
        val html = """<script>const videoUrl = "https://cdn.example.com/hls/master.m3u8";</script>"""
        val links = MyCimaServers.artLinks(html)
        assertEquals(1, links.size)
        assertEquals("https://cdn.example.com/hls/master.m3u8", links[0].url)
    }

    @Test fun artLinksEmptyWithoutVideoUrl() {
        assertTrue(MyCimaServers.artLinks("<html><body>no player here</body></html>").isEmpty())
        assertNull(MyCimaServers.artVideoUrl("<html></html>"))
    }

    @Test fun vidoneDecodesUnpaddedBase64() {
        // The live blob is 63 chars with no '=' padding.
        assertEquals(
            "https://okstream.online/embed-7w6w417xxhdv.html",
            MyCimaServers.vidoneTarget(vidoneUrl)
        )
    }

    @Test fun vidoneInvalidReturnsNull() {
        assertNull(MyCimaServers.vidoneTarget("https://mycima-my.com?vidoneplayer=!!!not-base64!!!"))
        assertNull(MyCimaServers.vidoneTarget("https://mycima-my.com/?edn_player=abc"))
        assertNull(MyCimaServers.vidoneTarget("https://example.com/"))
    }
}

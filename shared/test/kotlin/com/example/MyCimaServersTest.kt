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

    // v41: generic mycima-my.com base64 redirects (live values, 2026-11-28).
    @Test fun redirectTargetDecodesAllParamNames() {
        assertEquals(
            "https://okstream.online/embed-7w6w417xxhdv.html",
            MyCimaServers.redirectTarget(vidoneUrl)
        )
        assertEquals(
            "https://fastvip.space/e/wabxddopxsuu",
            MyCimaServers.redirectTarget(
                "https://mycima-my.com?mycimafsd=aHR0cHM6Ly9mYXN0dmlwLnNwYWNlL2Uvd2FieGRkb3B4c3V1"
            )
        )
        assertEquals(
            "https://linkfas2.ecotabia.online/download.php?id=Sikandar-2025-HD-1080p.mp4",
            MyCimaServers.redirectTarget(
                "https://mycima-my.com?slp_watch=aHR0cHM6Ly9saW5rZmFzMi5lY290YWJpYS5vbmxpbmUvZG93bmxvYWQucGhwP2lkPVNpa2FuZGFyLTIwMjUtSEQtMTA4MHAubXA0"
            )
        )
    }

    @Test fun redirectTargetSkipsPlayerIds() {
        // edn_player / my_player ids do not decode to http, so they are
        // not redirects - the ArtPlayer branch handles them instead.
        assertNull(MyCimaServers.redirectTarget(ednUrl))
        assertNull(MyCimaServers.redirectTarget("https://mycima-my.com/?my_player=ysuZfXLR"))
        assertNull(MyCimaServers.redirectTarget("https://example.com/?x=aHR0cHM6Ly9leGFtcGxlLmNvbQ"))
    }

    @Test fun directMediaDetection() {
        assertTrue(MyCimaServers.isDirectMedia("https://linkfas2.ecotabia.online/download.php?id=Sikandar-2025-HD-1080p.mp4"))
        assertTrue(MyCimaServers.isDirectMedia("https://cdn.example.com/hls/master.m3u8?t=abc"))
        assertFalse(MyCimaServers.isDirectMedia("https://fastvip.space/e/wabxddopxsuu"))
        assertFalse(MyCimaServers.isDirectMedia("https://okstream.online/embed-7w6w417xxhdv.html"))
    }

    // v41: okstream packed JS. Fixture is the real <script> eval block
    // from the Ebenezer embed page (okstream.online, 2026-11-28).
    @Test fun okstreamUnpacksToJwplayerSetup() {
        val unpacked = MyCimaServers.unpackPackedJs(doc("okstream_packed.html"))
        assertNotNull(unpacked)
        assertTrue(unpacked!!.contains("jwplayer(\"vplayer\").setup"))
        assertTrue(unpacked.contains("sources:"))
    }

    @Test fun okstreamMediaUrlIsPatternNotToken() {
        // The token in the URL expires (a fresh one is issued per page
        // load - the live Hunchback page already had a different token
        // and host path), so assert the shape, never the exact URL.
        val unpacked = MyCimaServers.unpackPackedJs(doc("okstream_packed.html"))!!
        val url = MyCimaServers.okstreamMediaUrl(unpacked)
        assertNotNull(url)
        assertTrue(url!!.startsWith("https://"))
        assertTrue(url.contains(".cloudcdn.casa/hls2/"))
        assertTrue(url.contains("master.m3u8"))
        assertTrue(url.contains("7w6w417xxhdv_h"))
    }

    @Test fun okstreamUnpackNullOnPlainPages() {
        assertNull(MyCimaServers.unpackPackedJs("<html><body>no player here</body></html>"))
        assertNull(MyCimaServers.unpackPackedJs("Video embed restricted for this domain"))
        assertNull(MyCimaServers.unpackPackedJs(doc("okstream_restricted.html")))
        assertNull(MyCimaServers.okstreamMediaUrl("jwplayer(\"vplayer\").setup({sources:[]})"))
    }

    // v44: fresh live fixtures, 2026-11-28 evening. The episode embed
    // (Romelia Senki ep 9, okstream embed-kuem22xw4z1q) proves the
    // unpacker still works on a different embed id with a fresh token.
    @Test fun episodeVidoneDecodesAndUnpacks() {
        val epVidone = "https://mycima-my.com?vidoneplayer=aHR0cHM6Ly9va3N0cmVhbS5vbmxpbmUvZW1iZWQta3VlbTIyeHc0ejFxLmh0bWw"
        assertEquals(
            "https://okstream.online/embed-kuem22xw4z1q.html",
            MyCimaServers.vidoneTarget(epVidone)
        )
        val unpacked = MyCimaServers.unpackPackedJs(doc("okstream_episode.html"))
        assertNotNull(unpacked)
        val url = MyCimaServers.okstreamMediaUrl(unpacked!!)
        assertNotNull(url)
        assertTrue(url!!.contains(".cloudcdn.casa/hls2/"))
        assertTrue(url.contains("master.m3u8"))
        assertTrue(url.contains("kuem22xw4z1q_o"))
    }

    // v44: a film with edn only (no vidone) yields exactly 1 edn link,
    // never a faked okstream link. Live value: "الكلام على ايه اول ليلة".
    @Test fun movie2EdnOnlySingleLink() {
        val html = """<script>const videoUrl = "https://ednlink.cddn.space/watch/%D9%81%D9%8A%D9%84%D9%85-%D8%A7%D9%84%D9%83%D9%84%D8%A7%D9%85-%D8%B9%D9%84%D9%8A-%D8%A7%D9%8A%D8%A9-mycima-cx.mp4";</script>"""
        val links = MyCimaServers.artLinks(html)
        assertEquals(1, links.size)
        assertEquals(
            "https://ednlink.cddn.space/watch/%D9%81%D9%8A%D9%84%D9%85-%D8%A7%D9%84%D9%83%D9%84%D8%A7%D9%85-%D8%B9%D9%84%D9%8A-%D8%A7%D9%8A%D8%A9-mycima-cx.mp4",
            links[0].url
        )
    }

    // v44: restricted-page detection that drives the retry loop.
    @Test fun okstreamRestrictedDetection() {
        assertTrue(MyCimaServers.isOkstreamRestricted(""))
        assertTrue(MyCimaServers.isOkstreamRestricted(doc("okstream_restricted.html")))
        assertTrue(MyCimaServers.isOkstreamRestricted("<html><body>no player here</body></html>"))
        assertTrue(MyCimaServers.isOkstreamRestricted("Video embed restricted for this domain"))
        assertFalse(MyCimaServers.isOkstreamRestricted(doc("okstream_packed.html")))
        assertFalse(MyCimaServers.isOkstreamRestricted(doc("okstream_episode.html")))
    }

    // v44: the embed fetch headers must never carry a Referer (any
    // Referer gets the 38-byte restricted page) and must force a
    // network fetch past OkHttp's cache.
    @Test fun okstreamEmbedHeadersHaveNoReferer() {
        val headers = MyCimaServers.OKSTREAM_EMBED_HEADERS
        assertFalse(headers.keys.any { it.equals("Referer", ignoreCase = true) })
        assertEquals("no-cache", headers["Cache-Control"])
        assertEquals(3, MyCimaServers.OKSTREAM_FETCH_ATTEMPTS)
    }

    // v45: the retry headers alternate fingerprints - the minimal
    // set has no Referer AND no Sec-Fetch-* (those can trip
    // Cloudflare's bot detection on some networks), and "Just a
    // moment" counts as restricted so the retry actually happens.
    @Test fun okstreamMinimalHeadersHaveNoRefererOrSecFetch() {
        val headers = MyCimaServers.OKSTREAM_MINIMAL_HEADERS
        assertFalse(headers.keys.any { it.equals("Referer", ignoreCase = true) })
        assertFalse(headers.keys.any { it.startsWith("Sec-Fetch", ignoreCase = true) })
        assertEquals("no-cache", headers["Cache-Control"])
        assertTrue(headers != MyCimaServers.OKSTREAM_EMBED_HEADERS)
    }

    @Test fun okstreamRestrictedDetectsJustAMoment() {
        assertTrue(
            MyCimaServers.isOkstreamRestricted(
                "<html><head><title>Just a moment...</title></head><body>challenge</body></html>"
            )
        )
    }
}

package com.example

import org.junit.Assert.*
import org.junit.Test

// Fixtures saved live from vidsrc.buzz on 2026-11-29 (Fight Club, tmdb 550).
class VidSrcTest {
    private fun res(n: String) = javaClass.classLoader!!.getResourceAsStream(n)!!.readBytes().toString(Charsets.UTF_8)
    private val buzz = "https://vidsrc.buzz"

    @Test fun targetFromUrls() {
        assertEquals(VidSrcParse.Target("movie", "550", null, null), VidSrcParse.target("https://vidsrc.to/embed/movie/550"))
        assertEquals(VidSrcParse.Target("tv", "1399", 2, 3), VidSrcParse.target("https://vidsrc.me/embed/tv/1399/2/3"))
        assertEquals(VidSrcParse.Target("tv", "1399", 2, 3), VidSrcParse.target("https://vidsrc.me/embed/tv?tmdb=1399&season=2&episode=3"))
        assertEquals(VidSrcParse.Target("movie", "550", null, null), VidSrcParse.target("https://vidsrc.me/embed/movie?tmdb=550"))
        assertNull(VidSrcParse.target("https://vidsrc.to/embed/tv/1399"))
        assertNull(VidSrcParse.target("https://example.com/x"))
        assertEquals("https://vidsrc.buzz/embed/tv/1399/2/3", VidSrcParse.embedUrl(buzz, VidSrcParse.target("https://vidsrc.to/embed/tv/1399/2/3")!!))
    }

    @Test fun qObjectAndServers() {
        val q = VidSrcParse.qObject(res("vidsrc/buzz_embed_movie.html"))!!
        assertEquals("movie", q.path("type").asText())
        assertEquals("tt0137523", q.path("id").asText())
        assertTrue(VidSrcParse.token(q)!!.startsWith("eyJ"))
        val qs = VidSrcParse.sourcesQuery(q)!!
        assertTrue(qs.startsWith("type=movie&id=tt0137523&s=0&e=0&t=eyJ"))
        val servers = VidSrcParse.servers(q)
        assertEquals(5, servers.size)
        assertEquals("VRS2-English", servers[0].name)
        assertTrue(servers.all { it.ref.startsWith("eyJ") })
    }

    @Test fun sourcesResponse() {
        val servers = VidSrcParse.servers(res("vidsrc/buzz_sources.json"))
        assertEquals(5, servers.size)
        assertEquals("XPK", servers.last().name)
        assertTrue(VidSrcParse.servers("not json").isEmpty())
    }

    @Test fun playResponses() {
        val hls = VidSrcParse.parsePlay(res("vidsrc/buzz_play_hls.json"), buzz)!!
        assertTrue(hls.isHls)
        assertTrue(hls.url.startsWith("https://vidsrc.buzz/_stream?id="))
        val mp4 = VidSrcParse.parsePlay(res("vidsrc/buzz_play_mp4.json"), buzz)!!
        assertFalse(mp4.isHls)
        assertEquals("https://s2.streamflixserver.site/movies/1999/fightclub.mkv", mp4.url)
        assertNull(VidSrcParse.parsePlay("""{"error":"unavailable"}""", buzz))
        assertNull(VidSrcParse.parsePlay("garbage", buzz))
    }

    @Test fun playUrlEncodesRefAndToken() {
        val u = VidSrcParse.playUrl(buzz, "a.b-c", "t/1")
        assertEquals("https://vidsrc.buzz/pl/api.php?a=play&ref=a.b-c&t=t%2F1", u)
    }

    @Test fun streamPlaylistLooksLikeHls() {
        val m = res("vidsrc/buzz_stream_head.m3u8")
        assertTrue(HlsProbe.isPlaylist(m))
        assertTrue(HlsProbe.hasSegments(m))
    }

    @Test fun lenientMediaScan() {
        val json = """{"a":{"file":"https:\/\/cdn.example.com\/v\/master.m3u8?t=1"},"b":"https://x.org/a/b.mp4","c":"https://x.org/a.jpg"}"""
        val found = VidSrcParse.scanMedia(json)
        assertEquals(listOf("https://cdn.example.com/v/master.m3u8?t=1", "https://x.org/a/b.mp4"), found)
        assertTrue(VidSrcParse.scanMedia("nothing here").isEmpty())
    }

    @Test fun multiEmbedTargetAndGate() {
        val t = MultiEmbedParse.target("https://multiembed.mov/directstream.php?video_id=1399&tmdb=1&s=1&e=2")!!
        assertEquals(MultiEmbedParse.Target("1399", true, 1, 2), t)
        assertEquals("https://multiembed.mov/?video_id=1399&tmdb=1&s=1&e=2", MultiEmbedParse.startUrl("https://multiembed.mov", t))
        val m = MultiEmbedParse.target("https://multiembed.mov/?video_id=550&tmdb=1")!!
        assertEquals("https://multiembed.mov/?video_id=550&tmdb=1", MultiEmbedParse.startUrl("https://multiembed.mov", m))
        assertNull(MultiEmbedParse.target("https://multiembed.mov/"))
        assertTrue(MultiEmbedParse.isGate(res("vidsrc/multiembed_gate_head.html")))
        assertFalse(MultiEmbedParse.isGate("<html>hello</html>"))
    }
}

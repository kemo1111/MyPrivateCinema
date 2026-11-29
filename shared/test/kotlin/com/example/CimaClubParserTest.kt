package com.example

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class CimaClubParserTest {
    private fun doc(n: String) = Jsoup.parse(javaClass.getResourceAsStream("/cimaclub/$n")!!.readBytes().toString(Charsets.UTF_8))
    private fun text(n: String) = javaClass.getResourceAsStream("/cimaclub/$n")!!.readBytes().toString(Charsets.UTF_8)

    // ---- live fixtures: /ar/movies and /ar/series, 2026-11-28 ----
    @Test fun movieCards() {
        val cards = CimaClubParser.cards(doc("movies.html"))
        assertEquals(20, cards.size)
        val first = cards.first()
        assertEquals("1726", first.tmdbId)
        assertEquals("آيرون مان", first.title)
        assertEquals(2008, first.year)
        assertEquals("آيرون-مان", first.slug)
        assertEquals(CimaClubParser.Kind.MOVIE, first.type)
        assertTrue(first.poster!!.startsWith("https://image.tmdb.org/t/p/w342/"))
        assertTrue(cards.all { it.title.isNotBlank() && it.poster != null })
    }

    @Test fun seriesCards() {
        val cards = CimaClubParser.cards(doc("series.html"))
        assertEquals(20, cards.size)
        val first = cards.first()
        assertEquals("42009", first.tmdbId)
        assertEquals("Black Mirror", first.title)
        assertEquals(2011, first.year)
        assertEquals(CimaClubParser.Kind.SERIES, first.type)
    }

    // ---- embed servers: the site's own 7, same order as api.min.js ----
    @Test fun movieEmbeds() {
        val embeds = CimaClubParser.embedSources("1726", false)
        assertEquals(7, embeds.size)
        assertEquals("https://embed.smashystream.com/playere.php?tmdb=1726", embeds[0].url)
        assertEquals("https://www.2embed.cc/embed/1726", embeds[1].url)
        assertEquals("https://vidlink.pro/movie/1726", embeds[2].url)
        assertEquals("https://player.videasy.net/movie/1726", embeds[3].url)
        assertEquals("https://vidsrc.me/embed/movie?tmdb=1726", embeds[4].url)
        assertEquals("https://vidsrc.to/embed/movie/1726", embeds[5].url)
        assertEquals("https://multiembed.mov/?video_id=1726&tmdb=1", embeds[6].url)
    }

    @Test fun seriesEmbeds() {
        val embeds = CimaClubParser.embedSources("42009", true, 1, 1)
        assertEquals(7, embeds.size)
        assertEquals("https://embed.smashystream.com/playere.php?tmdb=42009&season=1&episode=1", embeds[0].url)
        // v45: was ".../embedtv/42009&s=1&e=1" (no '?') - the '&'
        // becomes part of the path and the server rejects it.
        assertEquals("https://www.2embed.cc/embedtv/42009?s=1&e=1", embeds[1].url)
        assertEquals("https://vidlink.pro/tv/42009/1/1", embeds[2].url)
        assertEquals("https://vidsrc.to/embed/tv/42009/1/1", embeds[5].url)
    }

    // ---- v45: 2Embed data-src extraction (live fixtures 2026-11-28) ----
    @Test fun twoEmbedDataSrcMovie() {
        val src = CimaClubParser.twoEmbedDataSrc(text("twoembed_movie.html"))
        assertEquals("https://streamsrcs.2embed.cc/swish?id=wkkitxki0iya&ref=mdrct", src)
    }

    @Test fun twoEmbedDataSrcTv() {
        val src = CimaClubParser.twoEmbedDataSrc(text("twoembed_tv.html"))
        assertEquals("https://vidsrc.buzz/embed/tv/1726/1/1", src)
    }

    @Test fun twoEmbedDataSrcMissingReturnsNull() {
        assertNull(CimaClubParser.twoEmbedDataSrc("<html><body>no player</body></html>"))
        assertNull(CimaClubParser.twoEmbedDataSrc(""))
    }

    // ---- URL round-trip: detail URL carries the metadata load() needs ----
    @Test fun detailUrlRoundTrip() {
        val card = CimaClubParser.cards(doc("movies.html")).first()
        val url = CimaClubParser.detailUrl("https://www.cimaclub4u.com", card)
        val d = CimaClubParser.parseDetailUrl(url)!!
        assertEquals("1726", d.tmdbId)
        assertEquals(false, d.isSeries)
        assertEquals("آيرون مان", d.title)
        assertEquals(2008, d.year)
        assertEquals(card.poster, d.poster)
    }

    @Test fun episodeUrlParsesSeasonEpisode() {
        val url = "https://www.cimaclub4u.com/series?id=42009&slug=black-mirror&cc_title=Black%20Mirror&season=3&episode=4"
        val d = CimaClubParser.parseDetailUrl(url)!!
        assertEquals(true, d.isSeries)
        assertEquals(3, d.season)
        assertEquals(4, d.episode)
        assertEquals("Black Mirror", d.title)
    }

    @Test fun titleFromSlug() {
        assertEquals("Black Mirror", CimaClubParser.titleFromSlug("black-mirror", null))
        assertEquals("آيرون مان", CimaClubParser.titleFromSlug("آيرون-مان", null))
        assertEquals("Fallback", CimaClubParser.titleFromSlug("watch", "Fallback"))
        assertNull(CimaClubParser.latinTitle("آيرون-مان"))
        assertEquals("Black Mirror", CimaClubParser.latinTitle("black-mirror"))
    }

    // ---- search matching (Arabic-aware) ----
    @Test fun searchMatches() {
        val cards = CimaClubParser.cards(doc("movies.html")) + CimaClubParser.cards(doc("series.html"))
        assertTrue(cards.any { CimaClubParser.matches(it, "آيرون") })
        assertTrue(cards.any { CimaClubParser.matches(it, "ايرون") }) // alef forms
        assertTrue(cards.any { CimaClubParser.matches(it, "black mirror") })
        assertTrue(cards.none { CimaClubParser.matches(it, "الشاطر") })
    }

    // ---- TVMaze fixtures: search + /shows/305/episodes, 2026-11-28 ----
    @Test fun tvmazeShowLookup() {
        val shows = CimaClubParser.tvmazeShows(text("tvmaze_search_black_mirror.json"))
        assertEquals(305, shows.first().first)
        assertEquals("Black Mirror", shows.first().second)
        assertEquals(305, CimaClubParser.tvmazeShowId(text("tvmaze_search_black_mirror.json"), "Black Mirror"))
    }

    @Test fun tvmazeEpisodes() {
        val eps = CimaClubParser.tvmazeEpisodes(text("tvmaze_episodes_black_mirror.json"))
        assertEquals(32, eps.size)
        assertEquals(7, eps.map { it.season }.distinct().size)
        assertEquals(CimaClubParser.EpisodeInfo(1, 1, "The National Anthem"), eps.first())
        assertEquals(CimaClubParser.EpisodeInfo(7, 6, "USS Callister: Into Infinity"), eps.last())
    }

    // ---- v46: 2vcdn chain (live fixtures 2026-11-28) ----
    @Test fun swishPlayerUrlLiveFixture() {
        val html = text("swish.html")
        assertEquals("https://2vcdn.skin/e/wkkitxki0iya", CimaClubParser.swishPlayerUrl(html))
    }

    @Test fun swishPlayerUrlMissingReturnsNull() {
        assertNull(CimaClubParser.swishPlayerUrl("<html><body>no iframe</body></html>"))
    }

    @Test fun vcdnUnpackLiveFixture() {
        val html = text("vcdn_ironman.html")
        val unpacked = MyCimaServers.unpackPackedJs(html)
        assertNotNull(unpacked)
        val links = CimaClubParser.vcdnLinks(unpacked!!)
        assertEquals(3, links.size)
        assertEquals("hls4", links[0].first)
        assertTrue(links[0].second.startsWith("https://2vcdn.skin/stream/"))
        assertTrue(links[0].second.endsWith("/master.m3u8"))
        assertEquals("hls3", links[1].first)
        assertEquals("hls2", links[2].first)
    }

    @Test fun vcdnLinksSynthetic() {
        val unpacked = """links = {"hls4": "/stream/abc/1773932/master.m3u8", "hls2": "https://x.example/hls2/01/a/master.m3u8", "hls3": "https://y.example/hls3/01/a/master.txt"}"""
        val links = CimaClubParser.vcdnLinks(unpacked)
        assertEquals(3, links.size)
        assertEquals("https://2vcdn.skin/stream/abc/1773932/master.m3u8", links[0].second)
    }

    @Test fun vcdnLinksSkipsBlankAndDedupes() {
        val unpacked = """links = {"hls4": "", "hls2": "https://x.example/m.m3u8", "hls3": "https://x.example/m.m3u8"}"""
        val links = CimaClubParser.vcdnLinks(unpacked)
        assertEquals(1, links.size)
    }

    // ---- v46: vidsrc.buzz direct path (synthetic snippets) ----
    @Test fun vidsrcQuerySynthetic() {
        val html = """<script>Q = {"type":"movie","id":"tt0371746","s":0,"e":0,"t":"eyJjIjoiYWJjIn0.abc","ap":false}</script>"""
        val q = CimaClubParser.vidsrcQuery(html)
        assertNotNull(q)
        assertEquals("movie", q!!.type)
        assertEquals("tt0371746", q.id)
        assertEquals(0, q.season)
        assertEquals(0, q.episode)
        assertTrue(q.token.startsWith("eyJ"))
    }

    @Test fun vidsrcSourcesUrlSynthetic() {
        val html = """Q = {"type":"tv","id":"tt1234567","s":2,"e":3,"t":"tok123"}"""
        val url = CimaClubParser.vidsrcSourcesUrl(html)
        assertEquals("https://vidsrc.buzz/pl/api.php?a=sources&type=tv&id=tt1234567&s=2&e=3&t=tok123", url)
    }

    @Test fun vidsrcMediaUrlsSynthetic() {
        val json = """{"sources":[{"file":"https://cdn.example/a/master.m3u8"},{"file":"https://cdn.example/b.mp4"}], "poster":"https://cdn.example/p.jpg"}"""
        val urls = CimaClubParser.vidsrcMediaUrls(json)
        assertEquals(2, urls.size)
        assertTrue(urls[0].endsWith("master.m3u8"))
        assertTrue(urls[1].endsWith("b.mp4"))
    }

    @Test fun vidsrcMediaUrlsEmpty() {
        assertTrue(CimaClubParser.vidsrcMediaUrls("""{"error":"unavailable"}""").isEmpty())
    }

    @Test fun imdbIdFromEmbedMovie() {
        assertEquals("tt0371746", CimaClubParser.imdbIdFromEmbed(text("twoembed_movie.html")))
    }

    @Test fun arabicSubtitleUrlsPicksOnlyArabic() {
        val json = """{"subtitles":[{"id":"1","url":"https://s/en1","lang":"eng"},{"id":"2","url":"https://s/ar1","lang":"ara"},{"id":"3","url":"https://s/ar2","lang":"ara"},{"id":"4","url":"https://s/pe","lang":"per"}]}"""
        assertEquals(listOf("https://s/ar1", "https://s/ar2"), CimaClubParser.arabicSubtitleUrls(json))
    }
}

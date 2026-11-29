package com.example

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class MyCimaParserTest {
    private fun doc(n: String) = Jsoup.parse(javaClass.getResourceAsStream("/mycima/$n")!!.readBytes().toString(Charsets.UTF_8))

    @Test fun movieCards() {
        val cards = doc("list.html").select(MyCimaParser.CARD).mapNotNull { MyCimaParser.card(it) }
        assertEquals(3, cards.size)
        cards.forEach {
            assertEquals(MyCimaParser.Kind.MOVIE, it.type)
            assertTrue(it.url.startsWith("https://mycima.house/"))
            assertNotNull(it.poster)
            assertTrue(it.title.isNotBlank())
        }
    }

    @Test fun seriesCards() {
        val cards = doc("list_tv.html").select(MyCimaParser.CARD).mapNotNull { MyCimaParser.card(it) }
        assertEquals(2, cards.size)
        cards.forEach { assertEquals(MyCimaParser.Kind.SERIES, it.type) }
    }

    @Test fun ownServersOnly() {
        val s = MyCimaParser.servers(doc("movie.html"))
        assertTrue(s.isNotEmpty())
        assertTrue(s.all { it.startsWith("http") })
        assertEquals(s.size, s.distinct().size)
    }

    // ---- v41: direct download servers ("سيرفرات التحميل") ----
    // The movie.html fixture has no Download section (trimmed), so the
    // section is tested with inline HTML copied from the live Ebenezer
    // 2026 page (token is stable across fetches, 2026-11-28).
    @Test fun downloadLinksParsedWithLabel() {
        val html = """
            <html><body><div class="Download--Wecima--Single"><titleshape>سيرفرات التحميل</titleshape>
            <ul class="List--Download--Wecima--Single">
            <li><a href="https://mycima-my.com/?secure_stream=eJxFjMsOQDAQRb-m2xYpLbt6_UaDmYRgNEgkvl6Mhc3JyUnuHc8zHIVSCLRMNMsBgOQRugEVbBctWwdK1LmwqaitKPVLZ7gY9paZe04x0zH1N_NNj4Q37j6Jksz_X87xY8xefV2uQT8DDCaY.abc850a1d20a0b2e"><quality>تحميل مباشر</quality><resolution><i class="ion ion-md-tv"></i> 720p HD</resolution></a></li>
            </ul></div></body></html>
        """.trimIndent()
        val links = MyCimaParser.downloadLinks(Jsoup.parse(html))
        assertEquals(1, links.size)
        assertTrue(links[0].first.startsWith("https://mycima-my.com/?secure_stream="))
        assertEquals("تحميل مباشر 720p HD", links[0].second)
    }

    @Test fun downloadLinksEmptyWithoutSection() {
        assertTrue(MyCimaParser.downloadLinks(doc("movie.html")).isEmpty())
        assertTrue(MyCimaParser.downloadLinks(Jsoup.parse("<html></html>")).isEmpty())
    }

    @Test fun movieDetailHasNoEpisodes() {
        val d = MyCimaParser.detail(doc("movie.html"))
        assertTrue(d.episodes.isEmpty())
    }

    @Test fun seriesEpisodesSortedAndNumbered() {
        val d = MyCimaParser.detail(doc("series.html"))
        assertEquals(5, d.episodes.size)
        assertEquals(listOf(1, 2, 3, 4, 5), d.episodes.map { it.number })
        assertTrue(d.episodes.all { it.url.startsWith("https://mycima.house/") })
    }

    @Test fun emptyPageGivesNothing() {
        val e = Jsoup.parse("<html></html>")
        assertTrue(e.select(MyCimaParser.CARD).mapNotNull { MyCimaParser.card(it) }.isEmpty())
        assertTrue(MyCimaParser.servers(e).isEmpty())
    }

    // ---- v40: Melody template (maycima.co) ----

    @Test fun melodyDetect() {
        assertEquals(MyCimaParser.Template.MELODY, MyCimaParser.detect(doc("melody_list.html")))
        assertEquals(MyCimaParser.Template.WECIMA, MyCimaParser.detect(doc("list.html")))
        assertEquals(MyCimaParser.Template.UNKNOWN, MyCimaParser.detect(Jsoup.parse("<html></html>")))
    }

    @Test fun melodyMovieCards() {
        val cards = doc("melody_list.html").select(MyCimaParser.MELODY_CARD)
            .mapNotNull { MyCimaParser.cardMelody(it) }
        assertEquals(2, cards.size)
        cards.forEach {
            assertEquals(MyCimaParser.Kind.MOVIE, it.type)
            assertTrue(it.url.contains("watch.php?vid="))
            assertNotNull(it.poster)
            assertTrue(it.title.isNotBlank())
        }
    }

    @Test fun melodySeriesCards() {
        val cards = doc("melody_series.html").select(MyCimaParser.MELODY_CARD)
            .mapNotNull { MyCimaParser.cardMelody(it) }
        assertEquals(2, cards.size)
        cards.forEach {
            assertEquals(MyCimaParser.Kind.SERIES, it.type)
            assertTrue(it.url.contains("series.php"))
        }
    }

    @Test fun melodyWatchDetail() {
        val d = MyCimaParser.detailMelody(doc("melody_watch.html"))
        assertTrue(d.title.isNotBlank())
        assertNotNull(d.poster)
        assertTrue(d.episodes.isEmpty())
        assertTrue(MyCimaParser.servers(doc("melody_watch.html")).any { it.contains("embed.php") })
    }

    @Test fun melodySeriesDetailEpisodes() {
        val d = MyCimaParser.detailMelody(doc("melody_series_detail.html"))
        assertEquals(6, d.episodes.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), d.episodes.map { it.number })
        assertTrue(d.episodes.all { it.url.contains("watch.php?vid=") })
    }

    @Test fun melodyHasNext() {
        val p1 = Jsoup.parse("""<html><body><a href="movies.php?page=2">2</a></body></html>""")
        assertTrue(MyCimaParser.hasNextMelody(p1, 1))
        val p2 = Jsoup.parse("""<html><body><a href="movies.php?page=2">2</a></body></html>""")
        assertFalse(MyCimaParser.hasNextMelody(p2, 2))
    }
}

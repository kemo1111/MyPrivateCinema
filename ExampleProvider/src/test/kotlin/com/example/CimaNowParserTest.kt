package com.example

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class CimaNowParserTest {
    private fun doc(n: String) =
        Jsoup.parse(
            javaClass.getResourceAsStream("/cimanow/$n")!!.readBytes().toString(Charsets.UTF_8)
        )

    private fun html(n: String) =
        javaClass.getResourceAsStream("/cimanow/$n")!!.readBytes().toString(Charsets.UTF_8)

    // home.html: 1 slider article + first owl-body section of the
    // REAL /home/ page (July 2026 browser session).
    @Test fun homeCardsSliderPlusGrid() {
        val cards = CimaNowParser.cards(doc("home.html"))
        assertEquals(13, cards.size)
        val slider = cards.first()
        assertTrue(slider.title.contains("تحت السن"))
        assertEquals(2026, slider.year)
        assertEquals(CimaNowParser.Kind.SERIES, slider.type)
        assertTrue(slider.url.contains("/selary/"))
        assertTrue(slider.poster!!.contains("media6.cimanow.cc"))
        val grid = cards.drop(1)
        assertEquals(12, grid.size)
        val first = grid.first()
        assertEquals("Human Vapor", first.title)
        assertEquals(2026, first.year)
        assertEquals(CimaNowParser.Kind.SERIES, first.type)
        assertTrue(first.url.contains("human-vapor"))
        assertTrue(first.poster!!.contains("media6.cimanow.cc"))
        assertTrue(first.poster!!.contains("Human-Vapor"))
    }

    @Test fun homeCardsHaveNoNewsOrEmpty() {
        val cards = CimaNowParser.cards(doc("home.html"))
        assertTrue(cards.none { it.url.contains("/news/") })
        assertTrue(cards.none { it.title.isBlank() })
        assertTrue(cards.none { it.poster?.contains("loading.svg") == true })
        assertEquals(cards.size, cards.distinctBy { it.url }.size)
    }

    @Test fun gridCardEpisodeAndYear() {
        val d = doc("home.html")
        val a = d.select(CimaNowParser.GRID_CARD).first()!!
        assertEquals("2026", a.selectFirst("li[aria-label=year]")!!.text().trim())
        assertEquals("08", a.selectFirst("li[aria-label=episode]")!!.text().replace("الحلقة", "").trim())
        assertEquals("مسلسلات اجنبية", a.select("li[aria-label=tab]").first()!!.text().trim())
    }

    @Test fun hasNextFalseWithoutPager() {
        assertFalse(CimaNowParser.hasNext(doc("home.html"), 1))
        val withPager = Jsoup.parse(
            """<html><body><a class="page-numbers" href="https://cimanow.cc/الاحدث/page/2/">2</a></body></html>"""
        )
        assertTrue(CimaNowParser.hasNext(withPager, 1))
        assertFalse(CimaNowParser.hasNext(withPager, 2))
    }

    // detail_movie.html mirrors the verified live حليمو 2017 page
    // (title/poster/plot/year/category/cast/watch button).
    @Test fun movieDetail() {
        val d = CimaNowParser.detail(doc("detail_movie.html"), "https://cimanow.cc/فيلم-حليمو-اسطورة-الشواطئ-2017/")
        assertTrue(d.title.contains("حليمو"))
        assertEquals(2017, d.year)
        assertTrue(d.poster!!.contains("media6.cimanow.cc"))
        assertTrue(d.plot!!.contains("حليمو"))
        assertTrue(d.episodes.isEmpty())
        assertFalse(d.isSeries)
    }

    @Test fun movieWatchLinkDecodesToWatching() {
        val link = CimaNowParser.watchLink(doc("detail_movie.html"))
        assertNotNull(link)
        assertTrue(link!!.contains("freex2line"))
        assertEquals(
            "https://cimanow.cc/%d9%81%d9%8a%d9%84%d9%85-%d8%ad%d9%84%d9%8a%d9%85%d9%88-%d8%a7%d8%b3%d8%b7%d9%88%d8%b1%d8%a9-%d8%a7%d9%84%d8%b4%d9%88%d8%a7%d8%b7%d8%a6-2017/watching/",
            CimaNowWatch.watchingUrlFromFreex(link)
        )
    }

    // detail_series.html mirrors the verified live القصة الكاملة
    // series page (الموسم 1، 9 حلقة).
    @Test fun seriesDetailEpisodes() {
        val d = CimaNowParser.detail(doc("detail_series.html"), "https://cimanow.cc/selary/مسلسل-القصة-الكاملة-ج1/")
        assertTrue(d.title.contains("القصة الكاملة"))
        assertEquals(2026, d.year)
        assertTrue(d.isSeries)
        assertEquals(3, d.episodes.size)
        assertEquals(listOf(1, 2, 9), d.episodes.map { it.number })
        assertTrue(d.episodes[0].name.contains("الحلقة 1"))
        assertTrue(d.episodes.all { it.url.startsWith("https://cimanow.cc/") })
    }

    @Test fun emptyDocIsSafe() {
        val d = Jsoup.parse("<html><body></body></html>")
        assertTrue(CimaNowParser.cards(d).isEmpty())
        assertFalse(CimaNowParser.hasNext(d, 1))
        assertTrue(CimaNowParser.episodes(d).isEmpty())
        assertNull(CimaNowParser.watchLink(d))
    }
}

package com.example

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class FiveTvParserTest {
    private fun doc(n: String, base: String = "https://fr25284vu.5ivtv.in/") =
        Jsoup.parse(javaClass.getResourceAsStream("/fivetv/$n")!!.readBytes().toString(Charsets.UTF_8), base)
    private val base = "https://fr25284vu.5ivtv.in"

    @Test fun listingCards() {
        val cards = FiveTvParser.parseCards(doc("listing.html"), base)
        assertTrue(cards.size > 20)
        val m = cards.first { it.url.endsWith("/series/12-monkeys/") }
        assertEquals("12 Monkeys", m.title)
        assertEquals(2015, m.year)
        assertEquals(FiveTvParser.Kind.SERIES, m.type)
        assertNotNull(m.poster)
        assertTrue(cards.any { it.type == FiveTvParser.Kind.MOVIE })
        assertTrue(cards.any { it.url.contains("/episode/") && it.title.contains("الحلقة") })
        assertTrue(cards.all { it.url.startsWith("http") })
    }

    @Test fun movieDetail() {
        val d = FiveTvParser.parseDetail(doc("movie.html"), "$base/movie/the-journey-to-gyeong-ju-2026/", base)
        assertEquals("The Journey to Gyeong-ju 2026", d.title)
        assertEquals(2026, d.year)
        assertEquals(FiveTvParser.Kind.MOVIE, d.kind)
        assertTrue(d.episodes.isEmpty())
        assertNotNull(d.poster)
        assertNotNull(d.plot)
    }

    @Test fun watchServersAllListedActiveSigned() {
        for (f in listOf("watch.html", "movie.html")) {
            val s = FiveTvParser.parseWatchServers(doc(f), base)
            assertEquals(f, 6, s.size)
            assertEquals("71Stream", s[0].name)
            assertTrue(s[0].url.contains("ftv_sig="))
            assertTrue(s.drop(1).all { it.url.startsWith("http") })
            assertTrue(s.any { it.name == "Ultra4Vid" })
        }
    }

    @Test fun downloadServers() {
        val dl = FiveTvParser.parseDownloadServers(doc("watch.html"), base)
        assertEquals(6, dl.size)
        assertEquals("71Stream", dl[0].name)
        assertEquals(0, dl[0].quality)
        assertEquals(1080, dl.first { it.name == "Ultra4Vid" }.quality)
    }

    @Test fun qualityParsing() {
        assertEquals(0, FiveTvParser.parseQuality("WEB-DL"))
        assertEquals(480, FiveTvParser.parseQuality("HDCAM"))
        assertEquals(720, FiveTvParser.parseQuality("720p"))
    }
}

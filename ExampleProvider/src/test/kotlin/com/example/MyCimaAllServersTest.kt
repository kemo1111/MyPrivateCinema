package com.example

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class MyCimaAllServersTest {
    private val page = """
        <html><body>
        <ul id="watch">
          <li data-watch="https://mycima-my.com/?edn_player=abc">a</li>
          <li data-watch="https://mycima-my.com?vidoneplayer=aHR0cHM6Ly9va3N0cmVhbS5vbmxpbmUvZW1iZWQtYWJj">b</li>
          <li data-watch="https://fastvip.space/e/xyz">c</li>
        </ul>
        <div class="player"><iframe data-src="https://vidsrc.sh/embed/movie/1"></iframe>
        <iframe src="https://ads.doubleclick.net/x"></iframe><iframe src=""></iframe></div>
        <div class="List--Download--Wecima--Single"><ul>
          <li><a href="https://mycima-my.com/?secure_stream=AAA"><quality>تحميل مباشر</quality><resolution>1080p FHD</resolution></a></li>
          <li><a href="https://mycima-my.com/?secure_stream=BBB"><quality>تحميل مباشر</quality><resolution>720p HD</resolution></a></li>
          <li><a href="https://mycima-my.com/?secure_stream=CCC"><quality>تحميل مباشر</quality><resolution>480p SD</resolution></a></li>
          <li><a href="https://mixdrop.top/f/abc"><quality>Mixdrop</quality><resolution>720p</resolution></a></li>
          <li><a href="https://ads.doubleclick.net/click">ad</a></li>
        </ul></div>
        </body></html>
    """.trimIndent()

    @Test fun everyWatchServerAndFrameListed() {
        val s = MyCimaParser.servers(Jsoup.parse(page, "https://mycima.house/"))
        assertEquals(4, s.size)
        assertTrue(s.contains("https://fastvip.space/e/xyz"))
        assertTrue(s.contains("https://vidsrc.sh/embed/movie/1"))
        assertFalse(s.any { it.contains("doubleclick") })
    }

    @Test fun everyDownloadQualityAndHostListed() {
        val d = MyCimaParser.downloadLinks(Jsoup.parse(page, "https://mycima.house/"))
        assertEquals(4, d.size)
        assertEquals(listOf("تحميل مباشر 1080p FHD", "تحميل مباشر 720p HD", "تحميل مباشر 480p SD", "Mixdrop 720p"), d.map { it.second })
        assertFalse(d.any { it.first.contains("doubleclick") })
    }

    @Test fun noSectionNoDownloads() {
        assertTrue(MyCimaParser.downloadLinks(Jsoup.parse("<html><body><a href=\"https://x.com/a\">hi</a></body></html>", "https://mycima.house/")).isEmpty())
    }
}

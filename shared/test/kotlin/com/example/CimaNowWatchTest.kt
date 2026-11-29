package com.example

import org.junit.Assert.*
import org.junit.Test

class CimaNowWatchTest {
    private fun html(n: String) =
        javaClass.getResourceAsStream("/cimanow/$n")!!.readBytes().toString(Charsets.UTF_8)

    // Live freex shortlink from the حليمو 2017 detail page, 2026-11-28.
    private val freexUrl = "https://rm.freex2line.online/loadon/?link=aHR0cHM6Ly9jaW1hbm93LmNjLyVkOSU4MSVkOSU4YSVkOSU4NCVkOSU4NS0lZDglYWQlZDklODQlZDklOGElZDklODUlZDklODgtJWQ4JWE3JWQ4JWIzJWQ4JWI3JWQ5JTg4JWQ4JWIxJWQ4JWE5LSVkOCVhNyVkOSU4NCVkOCViNCVkOSU4OCVkOCVhNyVkOCViNyVkOCVhNi0yMDE3L3dhdGNoaW5nLw=="

    @Test fun freexLinkDecodesToWatchingUrl() {
        assertEquals(
            "https://cimanow.cc/%d9%81%d9%8a%d9%84%d9%85-%d8%ad%d9%84%d9%8a%d9%85%d9%88-%d8%a7%d8%b3%d8%b7%d9%88%d8%b1%d8%a9-%d8%a7%d9%84%d8%b4%d9%88%d8%a7%d8%b7%d8%a6-2017/watching/",
            CimaNowWatch.watchingUrlFromFreex(freexUrl)
        )
    }

    @Test fun freexLinkInvalidReturnsNull() {
        assertNull(CimaNowWatch.watchingUrlFromFreex("https://cimanow.cc/فيلم-حليمو/"))
        assertNull(CimaNowWatch.watchingUrlFromFreex("https://rm.freex2line.online/loadon/?link=!!!"))
    }

    @Test fun watchingUrlAppendsWatching() {
        assertEquals(
            "https://cimanow.cc/فيلم-حليمو-2017/watching/",
            CimaNowWatch.watchingUrl("https://cimanow.cc/فيلم-حليمو-2017/")
        )
        assertEquals(
            "https://cimanow.cc/selary/مسلسل-س/watching/",
            CimaNowWatch.watchingUrl("https://cimanow.cc/selary/مسلسل-س")
        )
    }

    // watch_encrypted.html is a legacy-format (_oArr) encrypted page
    // generated with the same scheme as the real July 2026 watch page
    // (key 118792); the reference Python decryptor round-trips it.
    @Test fun legacyDecryptRoundTrip() {
        val decrypted = CimaNowWatch.decryptLegacy(html("watch_encrypted.html"))
        assertNotNull(decrypted)
        assertTrue(decrypted!!.contains("""<ul class="tabcontent active" id="watch">"""))
        assertTrue(decrypted.contains("""data-index="66" data-id="136125">Upnshare"""))
        assertTrue(decrypted.contains("vkvideo.ru/video_ext.php?oid=-236424560"))
    }

    @Test fun decryptWatchPageTriesLegacy() {
        val decrypted = CimaNowWatch.decryptWatchPage(html("watch_encrypted.html"))
        assertNotNull(decrypted)
        assertTrue(decrypted!!.contains("id=\"watch\""))
    }

    @Test fun decryptWatchPageRejectsBlockPages() {
        assertNull(CimaNowWatch.decryptWatchPage("<html><head><title>Just a moment...</title></head><body>challenge</body></html>"))
        assertNull(CimaNowWatch.decryptWatchPage("<html><body>ستوب! المخرج عايز كدة</body></html>"))
        assertNull(CimaNowWatch.decryptWatchPage("<html><body>plain page</body></html>"))
        assertNull(CimaNowWatch.decryptWatchPage(""))
    }

    // AtobConfig (documented 2026-07-04): key = 25000 + (0x16f8e9 %
    // 68000) = 34513, base 35, subtract 2740, '*' delimiter.
    @Test fun atobConfigDecrypts() {
        val plain = "<ul id=\"watch\"><li data-index=\"66\">Upnshare</li></ul>"
        val cfg = "25000,68000,2740,35,16f8e9"
        val cfgB64 = java.util.Base64.getEncoder().encodeToString(cfg.toByteArray(Charsets.UTF_8))
        val key = 25000 + (0x16f8e9 % 68000)
        assertEquals(34513, key)
        fun toBase(n: Int, b: Int): String {
            val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
            var x = n
            if (x == 0) return "0"
            val sb = StringBuilder()
            while (x > 0) {
                sb.append(digits[x % b])
                x /= b
            }
            return sb.reverse().toString()
        }
        val chunks = plain.map { ch ->
            val n = (ch.code xor key) + 2740
            java.util.Base64.getEncoder().encodeToString(("x-" + toBase(n, 35)).toByteArray(Charsets.UTF_8))
        }
        // The real page stores the payload as *-separated base64
        // chunks inside one array element, joined by ''.
        val payload = chunks.joinToString("*")
        val page = "<html><script>var _cfg = atob('$cfgB64').split(','); " +
            "var _pLoad = _ve0955.join(''); var _ve0955 = ['$payload'];</script></html>"
        val decrypted = CimaNowWatch.decryptAtobConfig(page)
        assertNotNull(decrypted)
        assertEquals(plain, decrypted)
    }

    @Test fun atobConfigRejectsBadConfig() {
        assertNull(CimaNowWatch.decryptAtobConfig("<html><body>no cfg here</body></html>"))
        assertNull(
            CimaNowWatch.decryptAtobConfig(
                "<html><script>var _cfg = atob('aGVsbG8=').split(',');</script></html>"
            )
        )
    }

    // watch_decrypted.html is the REAL <ul id="watch"> block from the
    // decrypted July 2026 watch page (episode تحت السن الحلقة 1).
    @Test fun serversFromDecryptedWatchPage() {
        val servers = CimaNowWatch.servers(html("watch_decrypted.html"))
        assertEquals(6, servers.size)
        assertEquals(
            listOf("00", "66", "32", "7", "30", "12"),
            servers.map { it.index }
        )
        assertTrue(servers.all { it.postId == "136125" })
        assertEquals("Upnshare", servers[1].name)
        assertEquals("VK", servers[4].name)
        assertEquals("Uqload", servers[5].name)
    }

    @Test fun defaultEmbedFromDecryptedWatchPage() {
        assertEquals(
            "https://vkvideo.ru/video_ext.php?oid=-236424560&id=456239592",
            CimaNowWatch.defaultEmbed(html("watch_decrypted.html"))
        )
    }

    @Test fun serversEmptyOnDecoyPage() {
        // The anti-tamper decoy is an empty <div id="watch">.
        assertTrue(CimaNowWatch.servers("<html><body><div id=\"watch\"></div><div id=\"download\"></div></body></html>").isEmpty())
        assertNull(CimaNowWatch.defaultEmbed("<html><body><div id=\"watch\"></div></body></html>"))
    }

    // Real core.php?action=switch responses from the July 2026
    // browser session (post 136125).
    @Test fun switchUrlShape() {
        val server = CimaNowWatch.Server("66", "136125", "Upnshare")
        assertEquals(
            "https://cimanow.cc/wp-content/themes/Cima%20Now%20New/core.php?action=switch&index=66&id=136125",
            CimaNowWatch.switchUrl("https://cimanow.cc", server)
        )
    }

    @Test fun iframeFromSwitchResponses() {
        assertEquals(
            "https://uqload.is/embed-0rj7wc90e6u3.html",
            CimaNowWatch.iframeFromSwitch(
                """<iframe src="https://uqload.is/embed-0rj7wc90e6u3.html" scrolling="no" frameborder="0" width="700" height="430"></iframe>"""
            )
        )
        assertEquals(
            "https://cimanow.upns.online/#xpgsbi",
            CimaNowWatch.iframeFromSwitch(
                """<iframe src="https://cimanow.upns.online/#xpgsbi" scrolling="no" frameborder="0"></iframe>"""
            )
        )
        assertEquals(
            "https://bysetayico.com/e/kow50j8067hi",
            CimaNowWatch.iframeFromSwitch(
                """<iframe src="https://bysetayico.com/e/kow50j8067hi"></iframe>"""
            )
        )
        assertEquals(
            "https://ok.ru/videoembed/14775997565524",
            CimaNowWatch.iframeFromSwitch(
                """<iframe src="//ok.ru/videoembed/14775997565524"></iframe>"""
            )
        )
        assertNull(CimaNowWatch.iframeFromSwitch("<html><body>blocked</body></html>"))
        assertNull(CimaNowWatch.iframeFromSwitch(""))
    }

    @Test fun directMediaDetection() {
        assertTrue(CimaNowWatch.isDirectMedia("https://cdn.example.com/hls/master.m3u8?t=abc"))
        assertTrue(CimaNowWatch.isDirectMedia("https://cdn.example.com/video.mp4"))
        assertFalse(CimaNowWatch.isDirectMedia("https://uqload.is/embed-abc.html"))
        assertFalse(CimaNowWatch.isDirectMedia("https://cimanow.upns.online/#xpgsbi"))
    }

    // v45 fallback: wp-json -> post id -> core.php switch (no
    // Turnstile token needed for switch itself).
    @Test fun postSlugFromDetailUrl() {
        assertEquals(
            "فيلم-حليمو-اسطورة-الشواطئ-2017",
            CimaNowWatch.postSlug("https://cimanow.cc/فيلم-حليمو-اسطورة-الشواطئ-2017/")
        )
        assertEquals(
            "مسلسل-س-الحلقة-1",
            CimaNowWatch.postSlug("https://cimanow.cc/selary/مسلسل-س-الحلقة-1")
        )
        assertNull(CimaNowWatch.postSlug("https://cimanow.cc/"))
        assertNull(CimaNowWatch.postSlug(""))
    }

    @Test fun wpJsonUrlShape() {
        assertEquals(
            "https://cimanow.cc/wp-json/wp/v2/posts?slug=%D9%81%D9%8A%D9%84%D9%85-%D8%AD%D9%84%D9%8A%D9%85%D9%88-2017&per_page=1",
            CimaNowWatch.wpJsonUrl("https://cimanow.cc", "فيلم-حليمو-2017")
        )
    }

    @Test fun postIdFromWpJson() {
        // Fixture shaped like a real /wp-json/wp/v2/posts response.
        assertEquals("136125", CimaNowWatch.postIdFromWpJson(html("wp_posts.json")))
        assertNull(CimaNowWatch.postIdFromWpJson("[]"))
        assertNull(CimaNowWatch.postIdFromWpJson("{\"code\":\"rest_no_route\"}"))
        assertNull(CimaNowWatch.postIdFromWpJson("<html><head><title>Just a moment...</title></head></html>"))
    }

    @Test fun knownServerIndices() {
        assertEquals(6, CimaNowWatch.KNOWN_SERVER_INDICES.size)
        assertEquals("00" to "Cima Now", CimaNowWatch.KNOWN_SERVER_INDICES[0])
        assertEquals("12" to "Uqload", CimaNowWatch.KNOWN_SERVER_INDICES[5])
    }
}

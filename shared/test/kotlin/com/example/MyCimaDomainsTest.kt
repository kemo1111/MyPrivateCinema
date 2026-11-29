package com.example

import org.junit.Assert.*
import org.junit.Test

class MyCimaDomainsTest {
    private val validJson = """
        {
          "version": 1,
          "domains": [
            { "url": "https://mycima.house", "template": "wecima" },
            { "url": "https://mycima.gdn/", "template": "wecima" },
            { "url": "https://maycima.co", "template": "melody" }
          ]
        }
    """.trimIndent()

    @Test fun validConfigParsesInOrder() {
        val domains = MyCimaDomains.parseConfig(validJson)
        assertNotNull(domains)
        assertEquals(3, domains!!.size)
        assertEquals("https://mycima.house", domains[0].url)
        assertEquals(MyCimaDomains.Template.WECIMA, domains[0].template)
        // Trailing slash is stripped.
        assertEquals("https://mycima.gdn", domains[1].url)
        assertEquals(MyCimaDomains.Template.MELODY, domains[2].template)
    }

    @Test fun invalidJsonFallsBack() {
        assertNull(MyCimaDomains.parseConfig("not json at all"))
        assertNull(MyCimaDomains.parseConfig("""{"domains": []}"""))
        assertNull(MyCimaDomains.parseConfig("""{"url": "https://example.com"}"""))
    }

    @Test fun unknownTemplateIsDropped() {
        val json = """{"domains": [{"url": "https://example.com", "template": "other"}]}"""
        assertNull(MyCimaDomains.parseConfig(json))
    }

    @Test fun httpIsRejected() {
        val json = """{"domains": [{"url": "http://example.com", "template": "wecima"}]}"""
        assertNull(MyCimaDomains.parseConfig(json))
    }

    @Test fun defaultsStartWithPrimary() {
        assertEquals(MyCimaDomains.PRIMARY, MyCimaDomains.DEFAULT_DOMAINS.first())
        assertEquals("https://mycima.house", MyCimaDomains.PRIMARY.base)
        assertTrue(MyCimaDomains.DEFAULT_DOMAINS.map { it.url }.distinct().size == MyCimaDomains.DEFAULT_DOMAINS.size)
    }
}

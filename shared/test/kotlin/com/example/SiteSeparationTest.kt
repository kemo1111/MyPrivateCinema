package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Guards the per-site separation: a site's own files must not reference another site's code. */
class SiteSeparationTest {
    private val dir = File("src/main/kotlin/com/example")

    /** site -> (identifier prefix of its own code, files that belong to it) */
    private val sites = mapOf(
        "MyCima" to listOf("MyCimaProvider.kt", "MyCimaParser.kt", "MyCimaServers.kt", "MyCimaDomains.kt", "MyCimaGenres.kt"),
        "CimaClub" to listOf("CimaClubProvider.kt", "CimaClubParser.kt"),
        "CimaNow" to listOf("CimaNowProvider.kt", "CimaNowParser.kt", "CimaNowWatch.kt"),
        "CimaTime" to listOf("CimaTimeProvider.kt", "CimaTimeParser.kt"),
        "Cimamix" to listOf("CimamixProvider.kt", "CimamixParser.kt", "CimamixExtractors.kt"),
        "GetCima" to listOf("GetCimaProvider.kt", "GetCimaParser.kt", "GetCimaExtractors.kt")
    )

    private fun code(file: String): String {
        val t = File(dir, file).readText()
        return t.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("//[^\n]*"), " ")
    }

    @Test fun noSiteReferencesAnotherSitesCode() {
        val bad = mutableListOf<String>()
        for ((site, files) in sites) for (f in files) {
            val src = code(f)
            for (other in sites.keys - site) {
                // "Cimamix" and "CimaNow" etc. are distinct prefixes; word-start match only.
                if (Regex("\\b$other[A-Za-z]*\\b").containsMatchIn(src)) bad.add("$f -> $other")
            }
        }
        assertEquals("cross-site references: $bad", emptyList<String>(), bad)
    }

    @Test fun packedJsIsSharedHelperNotMyCima() {
        assertFalse(code("CimaClubProvider.kt").contains("MyCimaServers"))
        assertFalse(code("EmbedExtractors.kt").contains("MyCima"))
        assertTrue(code("CimaClubProvider.kt").contains("PackedJs"))
    }

    @Test fun packedJsUnpacks() {
        val html = "eval(function(p,a,c,k,e,d){}('0 1',2,2,'hello|world'.split('|')))"
        assertEquals("hello world", PackedJs.unpackPackedJs(html)?.trim())
    }

    @Test fun crossMergingIsOffByDefaultAndSitesAreIsolated() {
        assertFalse(CrossServerSettings.DEFAULT_ENABLED)
        assertTrue(CrossServers.isIsolated("MyCima Kemo"))
        assertTrue(CrossServers.isIsolated("Cima Club"))
        assertTrue(CrossServers.isIsolated("GetCima Kemo"))
    }
}

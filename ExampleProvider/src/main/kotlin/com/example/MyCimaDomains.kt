package com.example

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException

/**
 * v40: future-proof domain handling for MyCima.
 *
 * The site changes domain every few weeks and once even switched template
 * (wecimas.live -> maycima.co, Melody), which broke the v38 plugin
 * completely: every path returned the same homepage and the parser found
 * 0 cards, so the app showed empty rows that looked "stuck".
 *
 * Three layers protect against that now:
 *  1. Hardcoded fallback list below (primary first). Only domains that
 *     were verified live are listed: listings + search + detail must all
 *     return real cards, not a redirect to one homepage and not a
 *     Cloudflare challenge.
 *  2. Remote config at CONFIG_URL. The provider reads it at startup
 *     (cached ~6h) and uses it when it parses. To move the site again,
 *     edit ONLY mycima-domains.json on GitHub web - no rebuild needed.
 *     A failed or invalid fetch silently falls back to the hardcoded list.
 *  3. Live probing: pickWorking() tries each domain with a short timeout
 *     and keeps the first one that actually serves parseable listings,
 *     then caches that pick for ~30 minutes. A dead domain is skipped
 *     instead of hanging the home screen.
 *
 * Nothing here throws except coroutine cancellation, which always
 * propagates. Every network call has a short timeout.
 */
object MyCimaDomains {
    enum class Template { WECIMA, MELODY }

    data class Domain(val url: String, val template: Template) {
        val base: String get() = url.trimEnd('/')
    }

    val PRIMARY = Domain("https://mycima.house", Template.WECIMA)

    /** Last-resort list, used when the remote config cannot be read. */
    val DEFAULT_DOMAINS = listOf(
        PRIMARY,
        // Alias of mycima.house (redirects to it, same content). Verified
        // live 2026-11-28: identical listings to mycima.house.
        Domain("https://mycima.gdn", Template.WECIMA),
        // Melody template fallback. Verified live 2026-11-28:
        // /movies.php 28 cards, /all-series.php 20 cards, search 1/1.
        // Its servers are best-effort (see MyCimaParser.serversMelody).
        Domain("https://maycima.co", Template.MELODY),
    )

    const val CONFIG_URL =
        "https://raw.githubusercontent.com/kemo1111/MyPrivateCinema/master/mycima-domains.json"

    private const val CONFIG_TTL_MS = 6 * 60 * 60 * 1000L
    private const val PICK_TTL_MS = 30 * 60 * 1000L
    private const val PROBE_TIMEOUT_SEC = 8L

    private var cachedConfig: Pair<Long, List<Domain>>? = null
    private var cachedPick: Pair<Long, Domain>? = null

    /** Parse the remote-config JSON without any new dependency: each domain
     * object contributes one "url" and one "template" string. Returns null
     * when the text is not usable, so the caller falls back to defaults. */
    fun parseConfig(text: String): List<Domain>? {
        return try {
            val urls = Regex(""""url"\s*:\s*"([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList()
            val templates = Regex(""""template"\s*:\s*"([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList()
            if (urls.isEmpty() || urls.size != templates.size) return null
            val out = urls.zip(templates).mapNotNull { (u, t) ->
                val url = u.trim().trimEnd('/')
                val template = when (t.trim().lowercase()) {
                    "wecima" -> Template.WECIMA
                    "melody" -> Template.MELODY
                    else -> return@mapNotNull null
                }
                if (!url.startsWith("https://")) null else Domain(url, template)
            }.distinctBy { it.url }
            if (out.isEmpty()) null else out
        } catch (_: Exception) {
            null
        }
    }

    /** Remote config when readable, otherwise the hardcoded list. Cached. */
    suspend fun domains(): List<Domain> {
        val now = System.currentTimeMillis()
        cachedConfig?.let { (at, list) -> if (now - at < CONFIG_TTL_MS) return list }
        val remote = try {
            parseConfig(app.get(CONFIG_URL, timeout = PROBE_TIMEOUT_SEC).text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val list = remote ?: DEFAULT_DOMAINS
        cachedConfig = now to list
        return list
    }

    /** First domain that actually serves parseable listings. Cached ~30 min. */
    suspend fun pickWorking(domains: List<Domain>): Domain? {
        val now = System.currentTimeMillis()
        cachedPick?.let { (at, d) -> if (now - at < PICK_TTL_MS) return d }
        for (d in domains) {
            val probe = when (d.template) {
                Template.WECIMA -> "${d.base}/movies/"
                Template.MELODY -> "${d.base}/movies.php"
            }
            val ok = try {
                val body = app.get(probe, timeout = PROBE_TIMEOUT_SEC).text
                when (d.template) {
                    Template.WECIMA -> body.contains("Grid--WecimaPosts") && body.contains("GridItem")
                    Template.MELODY -> body.contains("pm-video-thumb") && body.contains("watch.php?vid=")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (ok) {
                cachedPick = now to d
                return d
            }
        }
        return null
    }

    /** Forget the cached pick, so the next call re-probes (used when the
     * active domain suddenly returns empty listings). */
    fun invalidatePick() {
        cachedPick = null
    }
}

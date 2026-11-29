package com.example

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

class FiveTvProvider : MainAPI() {
    override var mainUrl = "https://5tv.lol"
    override var name = "5TV Kemo"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AsianDrama
    )

    // Routes verified from 5tv_listing.html nav & section "تصفح أكثر" links.
    override val mainPage = mainPageOf(
        "/latest-movies/" to "جديد الأفلام",
        "/latest-series/" to "جديد الدراما",
        "/latest-episodes/" to "آخر الحلقات",
        "/category/أنمي/" to "جديد الأنمي",
        "/category/البرامج-الأسيوية/" to "جديد البرامج الأسيوية"
    )

    private val baseMutex = Mutex()
    @Volatile
    private var resolvedBase: String? = null

    private val seedHosts = listOf(
        "https://5tv.lol",
        "https://5tv.cam",
        "https://fr25284vu.5ivtv.in"
    )

    private inline fun <T> runSafe(default: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        default
    }

    /** Follow 5tv.lol redirect to the active numbered mirror (e.g. https://fr25284vu.5ivtv.in). */
    private suspend fun activeBase(): String {
        resolvedBase?.let { return it }
        return baseMutex.withLock {
            resolvedBase?.let { return@withLock it }
            for (seed in seedHosts) {
                val found = runSafe<String?>(null) {
                    val resp = app.get(seed, allowRedirects = true, timeout = 10L)
                    resp.okhttpResponse.use {
                        val u = resp.url.toHttpUrlOrNull() ?: return@use null
                        if (resp.code in 200..399) "${u.scheme}://${u.host}" else null
                    }
                }
                if (found != null) {
                    resolvedBase = found
                    mainUrl = found
                    return@withLock found
                }
            }
            mainUrl
        }
    }

    private fun originOf(url: String): String =
        url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}" } ?: mainUrl

    private fun FiveTvParser.Card.toSearchResponse(): SearchResponse = when (type) {
        FiveTvParser.Kind.MOVIE -> newMovieSearchResponse(title, url, TvType.Movie) {
            this.posterUrl = poster
            this.year = year
            this.quality = getQualityFromString(this@toSearchResponse.quality)
        }
        FiveTvParser.Kind.ANIME -> newAnimeSearchResponse(title, url, TvType.Anime) {
            this.posterUrl = poster
        }
        FiveTvParser.Kind.ASIAN_DRAMA -> newTvSeriesSearchResponse(title, url, TvType.AsianDrama) {
            this.posterUrl = poster
        }
        FiveTvParser.Kind.SERIES -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
            this.posterUrl = poster
        }
    }

    private fun FiveTvParser.Kind.toTvType(): TvType = when (this) {
        FiveTvParser.Kind.MOVIE -> TvType.Movie
        FiveTvParser.Kind.ANIME -> TvType.Anime
        FiveTvParser.Kind.ASIAN_DRAMA -> TvType.AsianDrama
        FiveTvParser.Kind.SERIES -> TvType.TvSeries
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = activeBase()
        // NOTE (guessed pagination): WordPress archive pagination is typically /page/N/; verify live.
        val path = request.data.trimEnd('/')
        val url = if (page <= 1) "$base$path/" else "$base$path/page/$page/"

        val (items, hasNext) = runSafe(emptyList<SearchResponse>() to false) {
            val doc = app.get(url, timeout = 15L).document
            val cards = FiveTvParser.parseCards(doc, base)
            if (cards.isNotEmpty()) {
                cards.map { it.toSearchResponse() } to FiveTvParser.hasNextPage(doc, page)
            } else if (page == 1) {
                // Fallback to the fixture-verified homepage sections if an archive layout differs.
                val homeDoc = app.get("$base/", timeout = 15L).document
                FiveTvParser.parseHomeSection(homeDoc, request.name, base)
                    .map { it.toSearchResponse() } to false
            } else {
                emptyList<SearchResponse>() to false
            }
        }
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        return runSafe(newSearchResponseList(emptyList(), false)) {
            val base = activeBase()
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            // Action verified from .ftv-quick-search__form (/search/?q=...); page param guessed.
            val url = if (page <= 1) "$base/search/?q=$q" else "$base/search/?q=$q&page=$page"
            val doc = app.get(url, timeout = 15L).document
            val items = FiveTvParser.parseCards(doc, base).map { it.toSearchResponse() }
            newSearchResponseList(items, FiveTvParser.hasNextPage(doc, page))
        }
    }

    override suspend fun search(query: String): List<SearchResponse> =
        runSafe(emptyList()) { search(query, 1)?.items.orEmpty() }

    override suspend fun load(url: String): LoadResponse {
        val base = activeBase()
        return runSafe(newMovieLoadResponse("5TV - تعذر تحميل الصفحة", url, TvType.Movie, url)) {
            val doc = app.get(url, timeout = 15L).document
            val d = FiveTvParser.parseDetail(doc, url, base)
            if (d.episodes.isNotEmpty()) {
                val eps = d.episodes.map { e ->
                    newEpisode(e.url) {
                        this.name = e.name
                        this.season = e.season
                        this.episode = e.episode
                    }
                }
                newTvSeriesLoadResponse(d.title, url, d.kind.toTvType(), eps) {
                    this.posterUrl = d.poster
                    this.backgroundPosterUrl = d.backdrop
                    this.plot = d.plot
                    this.year = d.year
                    this.tags = d.tags
                }
            } else {
                newMovieLoadResponse(d.title, url, TvType.Movie, url) {
                    this.posterUrl = d.poster
                    this.backgroundPosterUrl = d.backdrop
                    this.plot = d.plot
                    this.year = d.year
                    this.tags = d.tags
                }
            }
        }
    }

    private val DIRECT_MEDIA_RE = Regex("""\.(mp4|m3u8|mpd|mkv)(\?|#|$)""", RegexOption.IGNORE_CASE)

    private fun isDirectMedia(url: String): Boolean =
        DIRECT_MEDIA_RE.containsMatchIn(url.substringBefore('?').substringBefore('#'))

    private fun linkTypeFor(url: String): ExtractorLinkType = when {
        url.contains(".m3u8", ignoreCase = true) -> ExtractorLinkType.M3U8
        url.contains(".mpd", ignoreCase = true) -> ExtractorLinkType.DASH
        else -> ExtractorLinkType.VIDEO
    }

    /**
     * Resolve one watch or download host:
     *  1. Direct media file -> emit directly with parsed quality.
     *  2. CloudStream built-in loadExtractor first (handles VidMoly, Dood/DSVPlay, StreamHG, etc.).
     *  3. WebEmbedResolver.sniff fallback (handles signed 71Stream, Ultra4Vid, Morencius, etc.),
     *     sending the origin Referer matching referrerpolicy="origin" on the page's player iframe.
     */
    private suspend fun resolveHostLink(
        targetUrl: String,
        label: String,
        qualityHint: Int,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = runSafe(false) {
        if (isDirectMedia(targetUrl)) {
            callback(
                newExtractorLink(name, label, targetUrl, linkTypeFor(targetUrl)) {
                    this.referer = referer
                    this.quality = if (qualityHint > 0) qualityHint else Qualities.Unknown.value
                }
            )
            return@runSafe true
        }

        val extractorHit = AtomicBoolean(false)
        val wrappedCallback: (ExtractorLink) -> Unit = { link ->
            extractorHit.set(true)
            callback(link)
        }
        val viaExtractor = runSafe(false) {
            loadExtractor(targetUrl, referer, subtitleCallback, wrappedCallback)
        }
        if (viaExtractor || extractorHit.get()) return@runSafe true

        // Fallback: WebView sniff using the exact URL (preserves ftv_exp & ftv_sig when signed).
        WebEmbedResolver.sniff(
            source = name,
            label = label,
            embedUrl = targetUrl,
            referer = referer,
            callback = callback
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val base = activeBase()
        val doc = runSafe<Document?>(null) { app.get(data, timeout = 15L).document } ?: return false

        // Player iframe explicitly uses referrerpolicy="origin", so send "https://<mirror>/" as Referer.
        val embedReferer = "${originOf(data)}/"

        val watchServers = FiveTvParser.parseWatchServers(doc, base)
            .filterNot { it.isVipLocked && it.url.isBlank() }
        val watchUrls = watchServers.mapTo(hashSetOf()) { it.url }
        val downloadServers = FiveTvParser.parseDownloadServers(doc, base)
            .filter { it.url !in watchUrls }

        val found = AtomicBoolean(false)

        coroutineScope {
            // Resolve ALL watch servers (active signed iframe + all remaining tabs).
            for (srv in watchServers) {
                launch {
                    val label = listOf(srv.name, srv.qualityLabel)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    if (resolveHostLink(srv.url, label, srv.quality, embedReferer, subtitleCallback, callback)) {
                        found.set(true)
                    }
                }
            }

            // Resolve ALL download servers with their quality labels.
            for (dl in downloadServers) {
                launch {
                    val label = listOf("تحميل", dl.name, dl.qualityLabel)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    if (resolveHostLink(dl.url, label, dl.quality, embedReferer, subtitleCallback, callback)) {
                        found.set(true)
                    }
                }
            }
        }

        return found.get()
    }
}

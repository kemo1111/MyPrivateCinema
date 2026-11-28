package com.example

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import java.net.URLEncoder

class CimaClubProvider : MainAPI() {
    // Verified live 2026-11-28: cimaclub4u.com serves the real
    // CimaClub catalog (title "سيما كلوب – سينما للجميع"). The other
    // candidates are dead: cimclllb.sbs redirects to ww17.cimclllb.sbs
    // (a GDPR consent page, no catalog), cimaclub.com / .net time out,
    // cimaclub.org is a 114-byte parked page.
    override var mainUrl = "https://www.cimaclub4u.com"
    override var name = "Cima Club"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // Every row is one server-rendered category page (20 cards each).
    // ?page=2 renders the same 20 cards, so no row paginates.
    private val categories = listOf(
        "$mainUrl/ar/movies" to "أفلام",
        "$mainUrl/ar/series" to "مسلسلات",
        "$mainUrl/ar/arabic-movies" to "أفلام عربية",
        "$mainUrl/ar/foreign-movies" to "أفلام أجنبية",
        "$mainUrl/ar/turkish-series" to "مسلسلات تركية",
        "$mainUrl/ar/indian-series" to "مسلسلات هندية",
        "$mainUrl/ar/korean-series" to "مسلسلات كورية",
        "$mainUrl/ar/foreign-series" to "مسلسلات أجنبية"
    )

    override val mainPage = mainPageOf(*categories.map { it.first to it.second }.toTypedArray())

    private fun toSearchResult(el: org.jsoup.nodes.Element): SearchResponse? {
        val c = CimaClubParser.card(el) ?: return null
        val url = CimaClubParser.detailUrl(mainUrl, c)
        return when (c.type) {
            CimaClubParser.Kind.MOVIE -> newMovieSearchResponse(c.title, url, TvType.Movie) {
                this.posterUrl = c.poster
                this.year = c.year
            }
            CimaClubParser.Kind.SERIES -> newTvSeriesSearchResponse(c.title, url, TvType.TvSeries) {
                this.posterUrl = c.poster
                this.year = c.year
            }
        }
    }

    private suspend fun fetchCards(url: String): List<SearchResponse> {
        return try {
            val doc = app.get(url, timeout = 12L).document
            doc.select(CimaClubParser.CARD).mapNotNull { toSearchResult(it) }
                .distinctBy { it.url }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val home = try {
            fetchCards(request.data)
        } catch (_: Exception) {
            emptyList<SearchResponse>()
        }
        return newHomePageResponse(request.name, home, false)
    }

    // The site has no server-side search (its search page is a JS shell
    // over TMDB, which needs the site's API key). Search filters the
    // server-rendered catalog (8 sections, 125 distinct titles live)
    // with Arabic-aware matching instead.
    override suspend fun search(query: String, page: Int): SearchResponseList? {
        return try {
            val q = query.trim()
            if (q.isEmpty()) return newSearchResponseList(emptyList(), false)
            val found = categories.amap { (url, _) ->
                try {
                    val doc = app.get(url, timeout = 12L).document
                    CimaClubParser.cards(doc).filter { CimaClubParser.matches(it, q) }
                } catch (_: Exception) {
                    emptyList<CimaClubParser.Card>()
                }
            }.flatten().distinctBy { it.tmdbId }
            val items = found.mapNotNull { c ->
                val url = CimaClubParser.detailUrl(mainUrl, c)
                when (c.type) {
                    CimaClubParser.Kind.MOVIE -> newMovieSearchResponse(c.title, url, TvType.Movie) {
                        this.posterUrl = c.poster
                        this.year = c.year
                    }
                    CimaClubParser.Kind.SERIES -> newTvSeriesSearchResponse(c.title, url, TvType.TvSeries) {
                        this.posterUrl = c.poster
                        this.year = c.year
                    }
                }
            }
            newSearchResponseList(items, false)
        } catch (_: Exception) {
            newSearchResponseList(emptyList(), false)
        }
    }

    override suspend fun search(query: String): List<SearchResponse> =
        try {
            search(query, 1)?.items.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

    /** TVMaze episodes for a series title (free API, no key). Exact
     * name match wins; otherwise the top result only when it clearly
     * contains the title (avoids attaching the wrong show's episodes).
     * Empty when TVMaze has no match - the caller falls back to S1E1. */
    private suspend fun tvmazeEpisodes(title: String): List<CimaClubParser.EpisodeInfo> {
        return try {
            val q = URLEncoder.encode(title, "UTF-8")
            val searchJson = app.get("https://api.tvmaze.com/search/shows?q=$q", timeout = 10L).text
            val shows = CimaClubParser.tvmazeShows(searchJson)
            if (shows.isEmpty()) return emptyList()
            val nq = CimaClubParser.normalize(title)
            val picked = shows.firstOrNull { CimaClubParser.normalize(it.second) == nq }
                ?: shows.firstOrNull {
                    val n = CimaClubParser.normalize(it.second)
                    n.contains(nq) || nq.contains(n)
                } ?: return emptyList()
            val epsJson = app.get("https://api.tvmaze.com/shows/${picked.first}/episodes", timeout = 10L).text
            CimaClubParser.tvmazeEpisodes(epsJson)
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val d = CimaClubParser.parseDetailUrl(url)
            ?: return newMovieLoadResponse("Cima Club - تعذر تحميل الصفحة", url, TvType.Movie, url)
        val title = d.title?.takeIf { it.isNotBlank() }
            ?: CimaClubParser.titleFromSlug(d.slug, null)
        return try {
            if (!d.isSeries) {
                newMovieLoadResponse(title, url, TvType.Movie, url) {
                    this.posterUrl = d.poster
                    this.year = d.year
                    // Plot is not available: the detail page is a JS
                    // shell and metadata comes from TMDB (needs the
                    // site's API key, which this provider does not use).
                }
            } else {
                val latin = CimaClubParser.latinTitle(d.slug)
                val eps = if (latin != null) tvmazeEpisodes(latin) else emptyList()
                val episodes = if (eps.isNotEmpty()) {
                    eps.map { e ->
                        val epUrl = "$url&season=${e.season}&episode=${e.number}"
                        newEpisode(epUrl) {
                            this.name = e.name ?: "الحلقة ${e.number}"
                            this.season = e.season
                            this.episode = e.number
                        }
                    }
                } else {
                    // No TVMaze match (usually an Arabic-only title):
                    // one S1E1 entry - the same episode the site
                    // itself auto-plays first. No fake episode counts.
                    listOf(
                        newEpisode("$url&season=1&episode=1") {
                            this.name = "الحلقة 1"
                            this.season = 1
                            this.episode = 1
                        }
                    )
                }
                newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                    this.posterUrl = d.poster
                    this.year = d.year
                }
            }
        } catch (_: Exception) {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = d.poster
                this.year = d.year
            }
        }
    }

    /** All 7 servers the site lists for the title, in the site's own
     * order. One failing server never takes the others down.
     *
     * v45: Cloudstream has NO extractor for ANY of the 7 embed hosts
     * (verified against the 104 built-in extractors in
     * recloudstream/cloudstream), so plain loadExtractor returns
     * false for all of them. The 2Embed page is the one host whose
     * real player URL is in its own HTML (iframe data-src), so it
     * gets a custom path: fetch the page, take the data-src, and
     * hand THAT to loadExtractor (a StreamWish URL for movies,
     * which Cloudstream knows). The other 6 still go through
     * loadExtractor as before - they fail today, but stay as
     * fallbacks in case Cloudstream ever adds extractors for them.
     * SmashyStream/AnyEmbed needs a Turnstile attestation,
     * VidLink/VidSrc need WASM decryption, MultiEmbed is
     * Cloudflare-gated + encrypted - none of those can be done by
     * a plain MainAPI plugin (see README). */
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val d = CimaClubParser.parseDetailUrl(data) ?: return false
        val embeds = CimaClubParser.embedSources(d.tmdbId, d.isSeries, d.season, d.episode)
        var found = false
        embeds.amap { (label, embedUrl) ->
            try {
                if (label == "2Embed") {
                    if (resolveTwoEmbed(embedUrl, data, subtitleCallback, callback)) found = true
                } else if (loadExtractor(embedUrl, data, subtitleCallback, callback)) {
                    found = true
                }
            } catch (_: Exception) {
            }
        }
        return found
    }

    /** 2Embed: fetch the embed page, read the real player URL out
     * of <iframe id="iframesrc" data-src="...">, and resolve THAT
     * through loadExtractor (which unshortens it and matches the
     * StreamWish extractor). Falls back to the plain embed URL. */
    private suspend fun resolveTwoEmbed(
        embedUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val html = app.get(embedUrl, headers = mapOf("Referer" to referer), timeout = 15L).text
            val dataSrc = CimaClubParser.twoEmbedDataSrc(html)
            if (dataSrc != null && dataSrc.startsWith("http")) {
                if (loadExtractor(dataSrc, embedUrl, subtitleCallback, callback)) return true
            }
            loadExtractor(embedUrl, referer, subtitleCallback, callback)
        } catch (_: Exception) {
            try {
                loadExtractor(embedUrl, referer, subtitleCallback, callback)
            } catch (_: Exception) {
                false
            }
        }
    }
}

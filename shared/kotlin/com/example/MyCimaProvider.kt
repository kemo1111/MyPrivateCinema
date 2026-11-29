package com.example

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class MyCimaProvider : MainAPI() {
    // v40: the primary host. The ACTIVE host can change at runtime (see
    // activeDomain): when mycima.house dies, the provider tries the next
    // domain from MyCimaDomains (remote config first, hardcoded list as
    // fallback) instead of returning empty rows forever. mainPage below
    // only seeds the two row titles; getMainPage rebuilds the URLs from
    // the active domain and template every time.
    // 2026-11-28: wecimas.live redirects every path to maycima.co (a
    // different Melody template), so its Grid--WecimaPosts cards are gone.
    // mycima.house serves the same Wecima theme and was verified live:
    // /movies/ 55 cards, /series/ 41 cards, search 1/1, detail 2 servers.
    override var mainUrl = "https://mycima.house"
    override var name = "MyCima Kemo"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    // Startup is only these rows: the home waits for every row, so each row adds fresh-open time.
    // Every genre stays reachable by typing its exact name in search (see MyCimaGenres).
    override val mainPage = mainPageOf(
        "$mainUrl/movies/" to "أفلام",
        "$mainUrl/series/" to "مسلسلات"
    )

    private companion object {
        val listings = ListingLoader<SearchResponse>()
    }

    /** The domain currently serving us, picked live (see MyCimaDomains).
     * Updated whenever another domain is the first to return real cards. */
    private var active: MyCimaDomains.Domain? = null

    private suspend fun activeDomain(): MyCimaDomains.Domain {
        active?.let { return it }
        val domains = try {
            MyCimaDomains.domains()
        } catch (_: Exception) {
            MyCimaDomains.DEFAULT_DOMAINS
        }
        val picked = try {
            MyCimaDomains.pickWorking(domains)
        } catch (_: Exception) {
            null
        } ?: domains.first()
        active = picked
        mainUrl = picked.base
        return picked
    }

    private fun rowPath(domain: MyCimaDomains.Domain, row: String, page: Int): String {
        val base = domain.base
        return when (domain.template) {
            MyCimaDomains.Template.WECIMA -> when (row) {
                "مسلسلات" -> if (page > 1) "$base/series/?offset=$page" else "$base/series/"
                else -> if (page > 1) "$base/movies/page/$page/" else "$base/movies/"
            }
            MyCimaDomains.Template.MELODY -> when (row) {
                "مسلسلات" -> if (page > 1) "$base/all-series.php?page=$page" else "$base/all-series.php"
                else -> if (page > 1) "$base/movies.php?page=$page" else "$base/movies.php"
            }
        }
    }

    private fun searchPath(domain: MyCimaDomains.Domain, q: String, page: Int): String {
        val base = domain.base
        return when (domain.template) {
            MyCimaDomains.Template.WECIMA ->
                if (page > 1) "$base/search/$q/page/$page/" else "$base/search/$q"
            MyCimaDomains.Template.MELODY ->
                if (page > 1) "$base/search.php?keywords=$q&page=$page" else "$base/search.php?keywords=$q"
        }
    }

    private fun Element.toSearchResult(template: MyCimaParser.Template): SearchResponse? {
        val c = when (template) {
            MyCimaParser.Template.MELODY -> MyCimaParser.cardMelody(this)
            else -> MyCimaParser.card(this)
        } ?: return null
        return when (c.type) {
            MyCimaParser.Kind.MOVIE -> newMovieSearchResponse(c.title, c.url, TvType.Movie) {
                this.posterUrl = c.poster
                this.year = c.year
            }
            MyCimaParser.Kind.ANIME -> newAnimeSearchResponse(c.title, c.url, TvType.Anime) {
                this.posterUrl = c.poster
            }
            else -> newTvSeriesSearchResponse(c.title, c.url, TvType.TvSeries) {
                this.posterUrl = c.poster
            }
        }
    }

    /** Parse one fetched listing page with the template it actually used.
     * Unknown template (or an empty page) yields an empty list, never an
     * exception, so the caller can try the next domain. */
    private fun parseListing(doc: Document, page: Int): Pair<List<SearchResponse>, Boolean> {
        return try {
            when (MyCimaParser.detect(doc)) {
                MyCimaParser.Template.MELODY -> {
                    val items = doc.select(MyCimaParser.MELODY_CARD)
                        .mapNotNull { it.toSearchResult(MyCimaParser.Template.MELODY) }
                        .distinctBy { it.url }
                    items to MyCimaParser.hasNextMelody(doc, page)
                }
                MyCimaParser.Template.WECIMA -> {
                    val items = doc.select(MyCimaParser.CARD)
                        .mapNotNull { it.toSearchResult(MyCimaParser.Template.WECIMA) }
                        .distinctBy { it.url }
                    items to MyCimaParser.hasNext(doc)
                }
                MyCimaParser.Template.UNKNOWN -> emptyList<SearchResponse>() to false
            }
        } catch (_: Exception) {
            emptyList<SearchResponse>() to false
        }
    }

    /** Try each domain in order (active first) until one returns real
     * cards. The working domain becomes the active one. Never throws. */
    private suspend fun fetchListing(
        urls: List<Pair<MyCimaDomains.Domain, String>>,
        page: Int
    ): Pair<List<SearchResponse>, Boolean> {
        for ((domain, url) in urls) {
            val (items, hasNext) = try {
                parseListing(app.get(url, timeout = 12L).document, page)
            } catch (_: Exception) {
                emptyList<SearchResponse>() to false
            }
            if (items.isNotEmpty()) {
                active = domain
                mainUrl = domain.base
                return items to hasNext
            }
        }
        return emptyList<SearchResponse>() to false
    }

    private suspend fun candidateDomains(): List<MyCimaDomains.Domain> {
        val first = try { activeDomain() } catch (_: Exception) { MyCimaDomains.PRIMARY }
        val rest = try {
            MyCimaDomains.domains()
        } catch (_: Exception) {
            MyCimaDomains.DEFAULT_DOMAINS
        }
        return (listOf(first) + rest).distinctBy { it.url }
    }

    // mycima.house builds each listing page in 0.5-2s; the home screen asks
    // for every row together. ListingLoader limits that to 3 at a time,
    // retries once, never throws, bounds the whole call and caches only larger good pages.
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val home = try {
            val domains = candidateDomains()
            // /movies/ paginates as /movies/page/N/, but /series/ paginates as
            // /series/?offset=N (its /page/N/ URLs all render page 1).
            // /tvshows/ does not exist on mycima.house (404). Melody uses
            // ?page=N on movies.php / all-series.php.
            val urls = domains.map { it to rowPath(it, request.name, page) }
            listings.load("${request.name}/$page") { fetchListing(urls, page).first }
        } catch (_: Exception) {
            emptyList<SearchResponse>()
        }
        return newHomePageResponse(request.name, home, home.isNotEmpty())
    }

    private suspend fun fetchCards(
        urls: List<Pair<MyCimaDomains.Domain, String>>,
        page: Int
    ): Pair<List<SearchResponse>, Boolean> =
        fetchListing(urls, page)

    // Exact genre name (or "تصنيف <name>") searches by that genre label:
    // mycima.house has no /genres/<slug>/ pages (404), and Melody has
    // category.php categories, not these 23 labels, so a genre is just a
    // normal site search for its label on either template. Anything else
    // is normal site search.
    override suspend fun search(query: String, page: Int): SearchResponseList? {
        return try {
            val genre = MyCimaGenres.match(query)
            val q = (genre?.label ?: query).trim().replace(" ", "%20")
            val domains = candidateDomains()
            val urls = domains.map { it to searchPath(it, q, page) }
            val (items, hasNext) = fetchCards(urls, page)
            newSearchResponseList(items, hasNext)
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

    override suspend fun load(url: String): LoadResponse {
        return try {
            val doc = app.get(url).document
            val d = when (MyCimaParser.detect(doc)) {
                MyCimaParser.Template.MELODY -> MyCimaParser.detailMelody(doc)
                else -> MyCimaParser.detail(doc)
            }
            if (d.episodes.isNotEmpty()) {
                val episodes = d.episodes.map { e ->
                    newEpisode(e.url) {
                        this.name = e.name
                        this.episode = e.number
                    }
                }
                newTvSeriesLoadResponse(d.title, url, if (d.isAnime) TvType.Anime else TvType.TvSeries, episodes) {
                    this.posterUrl = d.poster
                    this.plot = d.plot
                    this.year = d.year
                }
            } else {
                newMovieLoadResponse(d.title, url, TvType.Movie, url) {
                    this.posterUrl = d.poster
                    this.plot = d.plot
                    this.year = d.year
                }
            }
        } catch (_: Exception) {
            // Never throw: a failed load opens as an empty movie page
            // instead of crashing the app flow.
            newMovieLoadResponse("MyCima - تعذر تحميل الصفحة", url, TvType.Movie, url)
        }
    }

    /** One server embed, resolved to playable links.
     * Custom mycima-my.com players are handled directly (see
     * MyCimaServers): loadExtractor does not know those hosts, so the
     * v39 code returned false for every film even though the detail
     * page listed 2 servers. Everything else still goes through
     * loadExtractor. Each server is isolated: one failing server never
     * takes the others down. */
    private suspend fun resolveServer(
        serverUrl: String,
        data: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            when {
                MyCimaServers.isArtPlayer(serverUrl) -> {
                    val html = app.get(
                        serverUrl,
                        headers = mapOf("Referer" to data),
                        timeout = 15L
                    ).text
                    val links = MyCimaServers.artLinks(html)
                    if (links.isEmpty()) {
                        // No videoUrl in the ArtPlayer page: try an extractor, then the app WebView.
                        loadExtractor(serverUrl, data, subtitleCallback, callback) ||
                            WebEmbedResolver.sniff("MyCima", "web edn", serverUrl, data, callback)
                    } else {
                        for ((quality, label, linkUrl) in links) {
                            val type = if (linkUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            callback(
                                newExtractorLink("MyCima", "edn $label", linkUrl, type) {
                                    this.referer = serverUrl
                                    this.quality = if (quality == MyCimaServers.AUTO_QUALITY) Qualities.Unknown.value else quality
                                }
                            )
                        }
                        true
                    }
                }
                MyCimaServers.isOkstream(serverUrl) -> {
                    resolveOkstream(serverUrl, subtitleCallback, callback)
                }
                MyCimaServers.redirectTarget(serverUrl) != null -> {
                    resolveRedirect(serverUrl, data, subtitleCallback, callback)
                }
                serverUrl.contains("embed.php") -> {
                    // Melody watch-page embed. Try it directly, then the
                    // inner third-party iframe on the embed page.
                    if (loadExtractor(serverUrl, data, subtitleCallback, callback)) {
                        true
                    } else {
                        val inner = try {
                            MyCimaParser.melodyEmbedInner(app.get(serverUrl, timeout = 10L).document)
                        } catch (_: Exception) {
                            null
                        }
                        inner != null && loadExtractor(inner, serverUrl, subtitleCallback, callback)
                    }
                }
                else -> {
                    val ok = try { loadExtractor(serverUrl, data, subtitleCallback, callback) } catch (_: Exception) { false }
                    // v47: JS-only TMDB embeds (vidsrc family etc.) have no extractor: sniff them in a WebView.
                    ok || (WebEmbedResolver.isJsEmbedHost(serverUrl) &&
                        WebEmbedResolver.sniff("MyCima", "web " + (runCatching { java.net.URI(serverUrl).host }.getOrNull() ?: "server"), serverUrl, data, callback))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** A mycima-my.com base64 redirect (vidoneplayer=, mycimafsd=,
     * slp_watch=, ...): decode it, then resolve the real target.
     * okstream targets go through the unpacker; direct media files
     * are played as-is; anything else goes to loadExtractor. */
    private suspend fun resolveRedirect(
        serverUrl: String,
        data: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val target = MyCimaServers.redirectTarget(serverUrl) ?: return false
        return when {
            MyCimaServers.isOkstream(target) -> resolveOkstream(target, subtitleCallback, callback)
            MyCimaServers.isDirectMedia(target) -> {
                val type = if (target.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback(
                    newExtractorLink("MyCima", "direct", target, type) {
                        this.referer = serverUrl
                        this.quality = Qualities.Unknown.value
                    }
                )
                true
            }
            else -> {
                val ok = try { loadExtractor(target, data, subtitleCallback, callback) } catch (_: Exception) { false }
                ok || (WebEmbedResolver.isJsEmbedHost(target) &&
                    WebEmbedResolver.sniff("MyCima", "web " + (runCatching { java.net.URI(target).host }.getOrNull() ?: "server"), target, "", callback))
            }
        }
    }

    /** okstream embed page: fetch it with NO Referer header at all
     * (app.get without headers sends none - and okstream answers
     * "Video embed restricted" to ANY Referer, so never add one),
     * unpack the packed JWPlayer JS and play its sources file
     * directly.
     *
     * v44: v41 did ONE bare fetch and fell back to loadExtractor on
     * any failure - and in real Cloudstream the source still did not
     * appear (screenshot 19:59), even though the v41 unpacker was
     * proven correct by compiling it and running it on fresh live
     * pages. The fetch itself is the fragile part: okstream answers
     * a 38-byte restricted page to any Referer, Cloudflare may
     * challenge the phone's IP/UA, and NiceHttp's CacheInterceptor
     * rewrites every response as cacheable on top of a 50 MiB OkHttp
     * cache, so one bad fetch can be replayed as a stale cached page.
     * So now: fetch with browser headers + Cache-Control: no-cache
     * (forces a real network fetch, never a stale cached page) and
     * retry up to 3 times when the page comes back restricted or
     * unpackable. Only after all attempts fail do we fall back to
     * loadExtractor (also with null referer). The ExtractorLink
     * deliberately sets NO referer either: the m3u8 was verified to
     * answer 200 with no Referer (master playlist, media playlist
     * and .ts segments alike).
     *
     * v46: the 3 attempts now run IN PARALLEL (async/awaitAll) with
     * different header fingerprints, and the first usable page wins.
     * Sequential attempts could burn ~20s on one slow/challenged
     * fetch + 700ms delay before the next even started, blowing
     * Cloudstream's internal loadLinks timeout while the other
     * servers had already succeeded. Parallelism cuts that to about
     * the time of one fetch, and gives every fingerprint an equal
     * chance instead of a fixed order. Each attempt has an explicit
     * 12s timeout so one slow attempt cannot hang the rest. */
    /** v51: loadExtractor does not know okstream/fastvip; the app WebView loads the embed with NO
     * Referer (okstream rejects any) and sniffs the real playlist, probe-checked. */
    private suspend fun okstreamFallback(
        embedUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val viaExtractor = try { loadExtractor(embedUrl, null, subtitleCallback, callback) } catch (_: Exception) { false }
        if (viaExtractor) return true
        println("MyCima: okstream direct path failed for " + (runCatching { java.net.URI(embedUrl).host }.getOrNull() ?: "?") + ", trying WebView")
        return WebEmbedResolver.sniff("MyCima", "okstream web", embedUrl, "", callback)
    }

    private suspend fun resolveOkstream(
        embedUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // v46: المحاولات الثلاث تعمل الآن بالتوازي (ببصمات ترويسات
        // مختلفة)، وأول صفحة صالحة تفوز. v44/v45 كانا يعملانها
        // بالتتابع: على شبكة بطيئة/متحدّية قد تحرق محاولة واحدة سيئة
        // 20 ثانية + 700ms قبل أن تبدأ التالية، فيتجاوز حلّ okstream
        // كله مهلة Cloudstream بينما السيرفرات الأخرى نجحت أصلاً.
        // التوازي يختصر ذلك إلى زمن جلبة واحدة تقريباً، ويعطي كل بصمة
        // فرصة متساوية بدلاً من ترتيب ثابت.
        val page: String? = try {
            coroutineScope {
                val winner = CompletableDeferred<String?>()
                val attempts = (0 until MyCimaServers.OKSTREAM_FETCH_ATTEMPTS).map { attempt ->
                    async {
                        val text = try {
                            val headers = if (attempt == 0) MyCimaServers.OKSTREAM_EMBED_HEADERS
                                else MyCimaServers.OKSTREAM_MINIMAL_HEADERS
                            app.get(embedUrl, headers = headers, timeout = MyCimaServers.OKSTREAM_ATTEMPT_TIMEOUT).text
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        if (text != null && !MyCimaServers.isOkstreamRestricted(text)) winner.complete(text)
                    }
                }
                // First usable page wins and the other fetches are cancelled; all failing gives null.
                val job = async { attempts.forEach { it.await() }; winner.complete(null) }
                val result = winner.await()
                job.cancel(); attempts.forEach { it.cancel() }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (page == null) {
            return okstreamFallback(embedUrl, subtitleCallback, callback)
        }
        val unpacked = try {
            MyCimaServers.unpackPackedJs(page)
        } catch (_: Exception) {
            null
        }
        // v46: بعض نسخ okstream تحمل مصادر غير مشفّرة؛ جرّب الصفحة
        // الخام أيضاً عندما لا توجد كتلة مشفّرة لفكّها.
        val media = unpacked?.let { MyCimaServers.okstreamMediaUrl(it) }
            ?: MyCimaServers.okstreamMediaUrl(page)
        if (media == null) {
            return okstreamFallback(embedUrl, subtitleCallback, callback)
        }
        val type = if (media.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        callback(
            newExtractorLink("okstream", "okstream", media, type) {
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    // Independent stage: only this site's own servers. No cross-site siblings.
    // Returns EVERY server the page lists: all watch servers (de-duplicated
    // when a redirect and its direct URL point at the same embed - the site
    // lists both for fastvip movies) PLUS the direct download servers
    // ("سيرفرات التحميل"), which are playable mp4 links. The page is
    // fetched once and shared by both lists.
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = try {
            app.get(data).document
        } catch (_: Exception) {
            return false
        }
        val servers = try {
            MyCimaParser.servers(doc)
                .distinctBy { MyCimaServers.redirectTarget(it) ?: it }
        } catch (_: Exception) {
            emptyList()
        }
        val found = AtomicBoolean(false)
        val downloads = try {
            MyCimaParser.downloadLinks(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        // Direct files (secure_stream, .mp4/.m3u8) need no network call: offer them first, so a slow
        // watch server can never delay them. Quality comes from the label (720p HD -> 720).
        val (direct, hosted) = downloads.partition { (url, _) -> url.contains("secure_stream") || MyCimaServers.isDirectMedia(url) }
        for ((url, label) in direct) {
            callback(
                newExtractorLink("MyCima", label, url, if (url.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {
                    this.referer = data
                    this.quality = MyCimaParser.qualityOf(label) ?: Qualities.Unknown.value
                }
            )
            found.set(true)
        }
        // Watch servers and non-direct download hosts resolve side by side; one failing never stops the rest.
        (servers + hosted.map { it.first }).distinct().amap { serverUrl ->
            try {
                if (resolveServer(serverUrl, data, subtitleCallback, callback)) found.set(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return found.get()
    }
}

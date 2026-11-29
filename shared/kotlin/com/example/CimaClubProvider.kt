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

    /** v46: لا يُمرَّر أي شيء إلى loadExtractor إطلاقاً — لا يوجد
     * مستخرج لأي من المضيفين السبعة في Cloudstream (تم التحقق من
     * الـ104)، والمطابقة الغامضة قد توجّه الروابط لمستخرج خاطئ
     * يعيد «نجاحاً» بلا أي رابط. السلسلة تُتبَّع بنفسها (2Embed ->
     * swish -> 2vcdn -> فك التشفير) بالإضافة إلى المسار المباشر
     * vidsrc.buzz. المضيفون الستة الآخرون متوقفون مؤقتاً: إذا أضاف
     * Cloudstream مستقبلاً مستخرجاً حقيقياً لأحدهم يمكن إعادة
     * توصيله حينها. */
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
                    var own = resolveTwoEmbed(embedUrl, data, subtitleCallback, callback)
                    // v46: مسار vidsrc.buzz المباشر (نفس الواجهة الخلفية
                    // لمضيف data-src الخاص بالمسلسلات).
                    if (resolveVidsrc(d.tmdbId, d.isSeries, d.season, d.episode, data, subtitleCallback, callback)) own = true
                    if (!own) own = WebEmbedResolver.sniff("Cima Club", "web 2Embed", embedUrl, data, callback)
                    if (own) found = true
                }
                // v47: كل مضيف JS يُجرَّب في WebView التطبيق (أول طلب m3u8/mp4 حقيقي).
                if (label != "2Embed") {
                    // v49: مستخرج مباشر لكل مضيف (يُستدعى بالاسم، بلا مطابقة غامضة) ثم WebView.
                    var direct = false
                    val ex: com.lagradost.cloudstream3.utils.ExtractorApi? = when (label) {
                        "VidSrc" -> VidSrcBuzz()
                        "VidSrc.to" -> VidSrcTo()
                        "MultiEmbed" -> MultiEmbed()
                        "VidLink" -> VidLinkExtractor()
                        "Videasy" -> VideasyExtractor()
                        "SmashyStream" -> SmashyStreamExtractor()
                        else -> null
                    }
                    if (ex != null) {
                        ex.getUrl(embedUrl, data, subtitleCallback) { l -> direct = true; callback(l) }
                    }
                    if (direct) found = true
                    else if (WebEmbedResolver.sniff("Cima Club", "web $label", embedUrl, data, callback)) found = true
                }
                // v46: المضيفون الستة الآخرون (SmashyStream, VidLink,
                // Videasy, VidSrc, VidSrc.to, MultiEmbed) لم يعودوا
                // يُمرَّرون إلى loadExtractor: لا يوجد مستخرج لأي منهم
                // في Cloudstream (تم التحقق من الـ104)، والمطابقة
                // الغامضة (>80 Levenshtein partialRatio) قد توجّه
                // روابطهم لمستخرج خاطئ يعيد «نجاحاً» بلا أي رابط —
                // وهذا بالضبط ما كان ينتج «سيرفر واحد ثم No Links Found».
            } catch (_: Exception) {
            }
        }
        return found
    }

    /** 2Embed، v46: اتّباع السلسلة التي يستخدمها الموقع نفسه بدلاً من
     * تمرير رابط الهيكل إلى loadExtractor (الذي لا يملك مستخرجاً له،
     * والذي قد يوجّهه لمستخرج خاطئ عبر المطابقة الغامضة فيعيد «نجاحاً»
     * بلا أي رابط):
     *   صفحة 2Embed -> data-src (صفحة swish) -> قاعدة swish.js ->
     *   2vcdn.skin/e/<id> -> فك تشفير JWPlayer -> hls4/hls3/hls2.
     * كل رابط يُعاد مباشرة كـExtractorLink (M3U8، والـReferer هو صفحة
     * 2vcdn). الحالة الحية 2026-11-28 (من جهاز التطوير): السلسلة تُحلّ
     * حتى النهاية، لكن مقاطع hls4 ميتة (TikTok 404)، وhls2/hls3
     * يجيبان 403 — فالاختبار على الهاتف هو الفيصل (عنوان IP جهاز
     * التطوير يتغيّر مع كل طلب، مما قد يكسر الروابط الموقّعة المرتبطة
     * بعنوان IP؛ بينما الهاتف له عنوان واحد ثابت نسبياً). */
    private suspend fun resolveTwoEmbed(
        embedUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            // صفحة 2Embed متذبذبة من جهاز التطوير (جسم فارغ/توقف TLS
            // أحياناً): محاولتان، الثانية بدون Referer.
            var embedHtml: String? = null
            for (attempt in 0 until 2) {
                try {
                    val h = if (attempt == 0) mapOf("Referer" to referer) else emptyMap<String, String>()
                    val t = app.get(embedUrl, headers = h, timeout = 15L).text
                    if (t.isNotBlank()) { embedHtml = t; break }
                } catch (_: Exception) { }
            }
            embedHtml?.let { loadArabicSubs(it, subtitleCallback) }
            val dataSrc = embedHtml?.let { CimaClubParser.twoEmbedDataSrc(it) } ?: return false
            val swishHtml = app.get(dataSrc, headers = mapOf("Referer" to embedUrl), timeout = 15L).text
            val playerUrl = CimaClubParser.swishPlayerUrl(swishHtml) ?: return false
            val playerHtml = app.get(playerUrl, headers = mapOf("Referer" to dataSrc), timeout = 15L).text
            val unpacked = PackedJs.unpackPackedJs(playerHtml) ?: return false
            val links = CimaClubParser.vcdnLinks(unpacked)
            if (links.isEmpty()) return false
            for ((key, link) in links) {
                callback(
                    newExtractorLink("Cima Club", "2vcdn $key", link, ExtractorLinkType.M3U8) {
                        this.referer = playerUrl
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** vidsrc.buzz، v46: المسار المباشر (وهو نفس مضيف data-src
     * للمسلسلات، ويُستخدم للأفلام أيضاً لأن صفحة تضمين الفيلم تحمل
     * نفس مشغّل Q بالتوكن):
     *   صفحة التضمين -> توكن Q -> /pl/api.php?a=sources -> روابط وسائط.
     * جهد أفضل: الـAPI يجيب 403 {"error":"unavailable"} من جهاز
     * التطوير، لذلك تُحلَّل الاستجابة بطريقة لا تعتمد على المخطط
     * (أي رابط .m3u8/.mp4 فيها). */
    private suspend fun resolveVidsrc(
        tmdbId: String, isSeries: Boolean, season: Int, episode: Int,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val embedUrl = if (!isSeries) "https://vidsrc.buzz/embed/movie/$tmdbId"
                else "https://vidsrc.buzz/embed/tv/$tmdbId/$season/$episode"
            val html = app.get(embedUrl, headers = mapOf("Referer" to referer), timeout = 15L).text
            val sourcesUrl = CimaClubParser.vidsrcSourcesUrl(html) ?: return false
            val json = app.get(sourcesUrl, headers = mapOf("Referer" to embedUrl), timeout = 15L).text
            val urls = CimaClubParser.vidsrcMediaUrls(json)
            if (urls.isEmpty()) return false
            for (u in urls) {
                val type = if (u.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback(
                    newExtractorLink("Cima Club", "vidsrc", u, type) {
                        this.referer = embedUrl
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Adds soft Arabic subtitles (OpenSubtitles via Stremio, keyless) for a movie's IMDb id. Best effort. */
    private suspend fun loadArabicSubs(embedHtml: String, subtitleCallback: (SubtitleFile) -> Unit) {
        try {
            val imdb = CimaClubParser.imdbIdFromEmbed(embedHtml) ?: return
            val json = app.get("https://opensubtitles-v3.strem.io/subtitles/movie/$imdb.json", timeout = 12L).text
            CimaClubParser.arabicSubtitleUrls(json).forEachIndexed { i, u ->
                subtitleCallback(SubtitleFile("العربية ${i + 1}", u))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}

package com.example

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class CimaNowProvider : MainAPI() {
    // Verified live 2026-11-28: cimanow.cc is the live domain (the
    // site's own Facebook page CimaNowVOD links it, search engines
    // crawl it daily, and the in-app fetcher reads it). Aliases
    // cimanow.cam / .tv / .net all 301-redirect to it; cimanow.live
    // redirects elsewhere (not the site); cimanow.com is unreliable;
    // cimanow.movnet.site does not answer. The site sits behind
    // Cloudflare and serves a custom "ستوب! المخرج عايز كدة" block
    // page to datacenter/VPN IPs, so requests from a phone in Egypt
    // pass while this dev VM is blocked - the provider is defensive
    // about that (empty rows, never a crash).
    override var mainUrl = "https://cimanow.cc"
    override var name = "Cima Now"

    // Per-provider Cloudflare session: only used when plain requests are
    // challenged; the user solves the check in a small window (no auto-bypass).
    private val cf = com.example.cf.CfSession("CimaNow")

    @Volatile private var lastInfo = ""

    private fun marker(code: Int, body: String): String {
        val t = body.take(4096).lowercase()
        val m = when {
            "ستوب" in t -> "stop-block"
            "just a moment" in t || "challenges.cloudflare.com" in t -> "cf-challenge"
            "cf-turnstile" in t -> "turnstile"
            t.isBlank() -> "empty"
            else -> "other"
        }
        return "HTTP $code ${body.length}b $m"
    }

    /**
     * Plain request first. [accept] decides whether a response is the real content; when it
     * is not (a Cloudflare page, a redirect to /home/, a block page) the user is asked once
     * to pass the check in a small window opened on [windowUrl] (the site page), then the
     * request is retried with the window's cookies. Nothing is solved automatically.
     */
    private suspend fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeout: Long = 15L,
        accept: ((String) -> Boolean)? = null,
        windowUrl: String = url
    ): String {
        val okCf: (com.example.cf.CfSession.HttpResult) -> Boolean = { r ->
            r.code in 200..299 && !cf.isChallenge(r.code, r.headers, r.body) && (accept == null || accept(r.body))
        }
        if (cf.hasClearance(url)) {
            val r = cf.get(url, headers, timeout, okCf, windowUrl)
            if (r != null && okCf(r)) { lastInfo = marker(r.code, r.body) + " (cf)"; return r.body }
        }
        val plain = try {
            app.get(url, headers = headers, timeout = timeout)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (plain != null) {
            lastInfo = marker(plain.code, plain.text)
            if (plain.code in 200..299 && !cf.isChallenge(plain.code, plain.headers, plain.text) &&
                (accept == null || accept(plain.text))) return plain.text
        }
        val viaCf = cf.get(url, headers, timeout, okCf, windowUrl)
        if (viaCf != null) {
            lastInfo = marker(viaCf.code, viaCf.body) + " (after window)"
            if (okCf(viaCf)) return viaCf.body
        } else {
            lastInfo += " | window: none/dismissed"
        }
        return plain?.text ?: throw java.io.IOException("blocked")
    }

    private suspend fun getDoc(url: String, headers: Map<String, String> = emptyMap(), timeout: Long = 15L) =
        org.jsoup.Jsoup.parse(getText(url, headers, timeout), url)


    /** Short stage notes for the last loadLinks run; shown as a toast only when nothing was found. */
    private fun toastDiag(notes: List<String>) {
        try {
            val a = com.example.cf.CloudStreamActivityLocator.currentActivity() ?: return
            val msg = "Cima Now: " + notes.joinToString(" | ")
            a.runOnUiThread { android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_LONG).show() }
        } catch (_: Throwable) {
        }
    }

    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // The catalog lives at /home/ and /الاحدث/ and /category/<slug>/
    // (the / landing page is a marketing page). Rows are the live
    // sections verified on the site; /الاحدث/ paginates as
    // /الاحدث/page/N/ and categories as /category/<slug>/page/N/.
    override val mainPage = mainPageOf(
        "$mainUrl/الاحدث/" to "الأحدث",
        "$mainUrl/category/افلام-اجنبية/" to "أفلام أجنبية",
        "$mainUrl/category/مسلسلات-اجنبية/" to "مسلسلات أجنبية",
        "$mainUrl/category/افلام-عربية/" to "أفلام عربية",
        "$mainUrl/category/مسلسلات-عربية/" to "مسلسلات عربية",
        "$mainUrl/category/افلام-هندية/" to "أفلام هندية",
        "$mainUrl/category/افلام-تركية/" to "أفلام تركية",
        "$mainUrl/category/مسلسلات-تركية/" to "مسلسلات تركية",
        "$mainUrl/category/افلام-نتفليكس/" to "أفلام نتفليكس",
        "$mainUrl/category/افلام-مارفل/" to "أفلام مارفل",
        "$mainUrl/category/رمضان/" to "رمضان",
        "$mainUrl/category/اطفال/" to "أطفال",
        "$mainUrl/category/برامج-تلفزيونية/" to "برامج تلفزيونية"
    )

    private fun rowUrl(row: String, page: Int): String {
        val base = when (row) {
            "الأحدث" -> "$mainUrl/الاحدث/"
            "أفلام أجنبية" -> "$mainUrl/category/افلام-اجنبية/"
            "مسلسلات أجنبية" -> "$mainUrl/category/مسلسلات-اجنبية/"
            "أفلام عربية" -> "$mainUrl/category/افلام-عربية/"
            "مسلسلات عربية" -> "$mainUrl/category/مسلسلات-عربية/"
            "أفلام هندية" -> "$mainUrl/category/افلام-هندية/"
            "أفلام تركية" -> "$mainUrl/category/افلام-تركية/"
            "مسلسلات تركية" -> "$mainUrl/category/مسلسلات-تركية/"
            "أفلام نتفليكس" -> "$mainUrl/category/افلام-نتفليكس/"
            "أفلام مارفل" -> "$mainUrl/category/افلام-مارفل/"
            "رمضان" -> "$mainUrl/category/رمضان/"
            "أطفال" -> "$mainUrl/category/اطفال/"
            "برامج تلفزيونية" -> "$mainUrl/category/برامج-تلفزيونية/"
            else -> "$mainUrl/الاحدث/"
        }
        return if (page > 1) "${base}page/$page/" else base
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val c = CimaNowParser.card(this) ?: return null
        return when (c.type) {
            CimaNowParser.Kind.SERIES -> newTvSeriesSearchResponse(c.title, c.url, TvType.TvSeries) {
                this.posterUrl = c.poster
                this.year = c.year
            }
            else -> newMovieSearchResponse(c.title, c.url, TvType.Movie) {
                this.posterUrl = c.poster
                this.year = c.year
            }
        }
    }

    private fun parseListing(doc: Document, page: Int): Pair<List<SearchResponse>, Boolean> {
        return try {
            val items = CimaNowParser.cards(doc)
                .mapNotNull { c ->
                    when (c.type) {
                        CimaNowParser.Kind.SERIES -> newTvSeriesSearchResponse(c.title, c.url, TvType.TvSeries) {
                            this.posterUrl = c.poster
                            this.year = c.year
                        }
                        else -> newMovieSearchResponse(c.title, c.url, TvType.Movie) {
                            this.posterUrl = c.poster
                            this.year = c.year
                        }
                    }
                }.distinctBy { it.url }
            items to CimaNowParser.hasNext(doc, page)
        } catch (_: Exception) {
            emptyList<SearchResponse>() to false
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (items, hasNext) = try {
            parseListing(getDoc(rowUrl(request.name, page)), page)
        } catch (_: Exception) {
            emptyList<SearchResponse>() to false
        }
        return newHomePageResponse(request.name, items, hasNext)
    }

    // Site search is /?s=<query> (the header form GETs to the site
    // root with input name "s"). Verified live: /?s=حليمو returns
    // the search page titled with the query.
    override suspend fun search(query: String, page: Int): SearchResponseList? {
        return try {
            val q = query.trim().replace(" ", "%20")
            val url = if (page > 1) "$mainUrl/?s=$q&paged=$page" else "$mainUrl/?s=$q"
            val (items, hasNext) = parseListing(getDoc(url), page)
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
            val doc = getDoc(url)
            val d = CimaNowParser.detail(doc, url)
            if (d.isSeries || d.episodes.isNotEmpty()) {
                val episodes = d.episodes.map { e ->
                    newEpisode(e.url) {
                        this.name = e.name
                        this.episode = e.number
                    }
                }
                newTvSeriesLoadResponse(d.title, url, TvType.TvSeries, episodes) {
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
            newMovieLoadResponse("Cima Now - تعذر تحميل الصفحة", url, TvType.Movie, url)
        }
    }

    /** One embed URL, resolved to playable links. Direct media
     * files are played as-is; everything else goes through
     * loadExtractor. Isolated: one failing embed never takes the
     * others down. */
    private suspend fun resolveEmbed(
        embedUrl: String,
        referer: String,
        name: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            if (CimaNowWatch.isDirectMedia(embedUrl)) {
                val type = if (embedUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback(
                    newExtractorLink("Cima Now", name, embedUrl, type) {
                        this.referer = referer
                        this.quality = Qualities.Unknown.value
                    }
                )
                true
            } else {
                // Count what really comes out: loadExtractor returns true even when the
                // extractor emitted nothing, which used to end in "No links found".
                var emitted = 0
                val counted: (ExtractorLink) -> Unit = { link ->
                    emitted++
                    callback(link)
                }
                loadExtractor(embedUrl, referer, subtitleCallback, counted)
                if (emitted == 0) {
                    CimaNowPageScan.scan(embedUrl, referer, subtitleCallback, counted)
                }
                emitted > 0
            }
        } catch (_: Exception) {
            false
        }
    }

    // Watch flow (see CimaNowWatch for the full documented chain):
    // the detail page's watch button is a freex shortlink, and the
    // real watch page is encrypted and gated by a Cloudflare
    // Turnstile captcha that only a real browser can solve. So the
    // provider tries TWO paths, in order:
    //  1. Direct: fetch <detail-url>watching/ with the detail page
    //     as Referer; if the server answers with an encrypted watch
    //     page, decrypt it, read the <ul id="watch"> server list,
    //     and resolve every server through core.php?action=switch.
    //  2. v45 fallback: WordPress REST API -> post id -> the same
    //     core.php?action=switch for each known server index. The
    //     switch endpoint itself needs no Turnstile token, so if
    //     the phone can reach wp-json + core.php, real servers come
    //     back even while the watch page stays gated. Best effort
    //     and unverified from the dev VM (Cloudflare 403s the whole
    //     domain there) - see CimaNowWatch + README.
    // When both paths fail this returns false instead of fake
    // links; browsing/search/detail still work. A WebView surf
    // (open the watch page, let the user solve the captcha, read
    // the stream off the network) is the only way to play when
    // the gate is up, and it is out of scope for this plain
    // MainAPI provider - see README.
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val ok = loadLinksInner(data, subtitleCallback, callback, notes)
        if (!ok) toastDiag(notes.toList().ifEmpty { listOf("no result") })
        return ok
    }

    private suspend fun loadLinksInner(
        data: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        notes: MutableList<String>
    ): Boolean {
        var found = false
        // ---- Path 1: direct watching/ page ----
        val watchingUrl = CimaNowWatch.watchingUrl(data)
        val rawHtml = try {
            // The gate redirects blocked requests to /home/; that
            // page is not an encrypted watch page, so decrypting it
            // returns null and we fall through to path 2 below.
            getText(watchingUrl, mapOf("Referer" to data), 12L, { h -> runCatching { CimaNowWatch.decryptWatchPage(h) }.getOrNull() != null }, data)
        } catch (e: Exception) {
            notes.add("watch page: ${e.javaClass.simpleName}")
            null
        }
        notes.add("watch: $lastInfo")
        val decrypted = rawHtml?.let {
            try {
                CimaNowWatch.decryptWatchPage(it)
            } catch (_: Exception) {
                null
            }
        }
        if (rawHtml != null && decrypted == null) notes.add("watch page gated/not decryptable")
        if (decrypted != null) {
            val servers = try {
                CimaNowWatch.servers(decrypted)
            } catch (_: Exception) {
                emptyList()
            }
            notes.add("servers ${servers.size}")
            if (servers.isNotEmpty()) {
                // The page's own selected embed, if present, is free.
                try {
                    CimaNowWatch.defaultEmbed(decrypted)?.let { embed ->
                        if (resolveEmbed(embed, watchingUrl, "Cima Now", subtitleCallback, callback)) found = true
                    }
                } catch (_: Exception) {
                }
                servers.amap { server ->
                    try {
                        val switchHtml = getText(CimaNowWatch.switchUrl(mainUrl, server), mapOf("Referer" to watchingUrl), 15L)
                        val embed = CimaNowWatch.iframeFromSwitch(switchHtml) ?: return@amap
                        if (resolveEmbed(embed, watchingUrl, server.name, subtitleCallback, callback)) found = true
                    } catch (_: Exception) {
                    }
                }
            }
        }
        if (found) return true
        // ---- Path 2 (v45 fallback): wp-json -> post id -> switch ----
        // v46: استدعاءات switch الستة تعمل بالتوازي (amap) بدلاً من واحداً
        // تلو الآخر: بالتتابع كان يمكن أن تحرق 6 × 15 ثانية = 90 ثانية بعد
        // محاولة المسار المباشر. واستعلام wp-json يحصل على محاولة ثانية
        // بترويسات مخفّفة (بدون Referer) إذا لم تُرجع الأولى معرّف منشور.
        try {
            val slug = CimaNowWatch.postSlug(data) ?: return false
            val wpJson = wpJsonWithFallback(slug, data)
            if (wpJson == null) { notes.add("wp-json: $lastInfo"); return false }
            val postId = CimaNowWatch.postIdFromWpJson(wpJson)
            if (postId == null) { notes.add("wp-json no post id (${wpJson.length}b)"); return false }
            notes.add("post $postId")
            CimaNowWatch.KNOWN_SERVER_INDICES.amap { (index, name) ->
                try {
                    val server = CimaNowWatch.Server(index, postId, name)
                    val switchHtml = getText(CimaNowWatch.switchUrl(mainUrl, server), mapOf("Referer" to data), 15L)
                    val embed = CimaNowWatch.iframeFromSwitch(switchHtml)
                    if (embed == null) { notes.add("$name: no iframe (${switchHtml.length}b)"); return@amap }
                    if (resolveEmbed(embed, data, name, subtitleCallback, callback)) found = true
                    else notes.add("$name: embed unresolved")
                } catch (e: Exception) {
                    notes.add("$name: ${e.javaClass.simpleName}")
                }
            }
        } catch (_: Exception) {
        }
        return found
    }

    /** استعلام wp-json مع محاولة ثانية بترويسات مخفّفة (بدون Referer):
     * أحياناً يتحدّى Cloudflare المحاولة الأولى المُبصَّمة ويمرّر
     * الثانية الأبسط. يعيد نص الاستجابة الخام، أو null إذا فشلت
     * المحاولتان. */
    private suspend fun wpJsonWithFallback(slug: String, referer: String): String? {
        val url = CimaNowWatch.wpJsonUrl(mainUrl, slug)
        val first = try {
            getText(url, mapOf("Referer" to referer), 15L, { j -> CimaNowWatch.postIdFromWpJson(j) != null }, referer)
        } catch (_: Exception) {
            null
        }
        if (first != null && CimaNowWatch.postIdFromWpJson(first) != null) return first
        return try {
            getText(url, emptyMap(), 15L, { j -> CimaNowWatch.postIdFromWpJson(j) != null }, referer)
        } catch (_: Exception) {
            null
        }
    }
}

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

    // Watch flow (v5, real-browser handoff):
    //  1. Read the detail page and take the freex shortlink behind its watch
    //     button (falls back to the detail page itself, where the user taps the
    //     site's own watch button in the browser).
    //  2. Open it in the phone's real browser and ask the user to paste the final
    //     cimanow.cc/.../watching/?token=<64 hex> address (CimaNowBrowserHandoff).
    //     Cloudflare rejects the embedded WebView on freex2line.online, so the
    //     check is never loaded in-app and nothing is bypassed.
    //  3. Load only that validated watching page in a small WebView and collect
    //     the embed iframes and direct m3u8/mp4 requests (CimaNowWebView).
    // When this fails it returns false instead of fake links; browsing, search
    // and detail pages still work.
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
        val found = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            val activity = com.example.cf.CloudStreamActivityLocator.currentActivity()
            if (activity == null) { notes.add("no activity"); return false }
            val freex = try {
                CimaNowWatch.freexLink(getText(data, emptyMap(), 12L, null, data))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (freex == null) notes.add("no freex link")
            val watchUrl = CimaNowBrowserHandoff.ask(activity, freex ?: data, "Cima Now")
            if (watchUrl == null) { notes.add("cancelled"); return false }
            val res = CimaNowWebView.harvest(activity, watchUrl, "Cima Now")
            notes.add("webview: ${res.embeds.size} embeds ${res.directMedia.size} media")
            for (m in res.directMedia) {
                try {
                    if (resolveEmbed(m, res.finalUrl ?: watchUrl, "Cima Now", subtitleCallback, callback)) found.set(true)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            res.embeds.amap { embed ->
                try {
                    if (resolveEmbed(embed, res.finalUrl ?: watchUrl, CimaNowWatch.hostName(embed), subtitleCallback, callback)) found.set(true)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            notes.add(e.javaClass.simpleName)
        }
        return found.get()
    }
}

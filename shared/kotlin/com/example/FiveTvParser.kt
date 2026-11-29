package com.example

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Pure HTML parser for 5TV (5tv.lol -> numbered mirror e.g. fr25284vu.5ivtv.in).
 *
 * Fixture-verified against 5tv_listing.html, 5tv_movie.html, and 5tv_watch_section.html:
 *  - Home listing cards: article.ftv-home-poster-card, article.ftv-home-episode-card
 *  - Movie hero: section.ftv-content-hero (--ftv-backdrop), h1.ftv-content-hero__title,
 *    div.ftv-content-hero__year a, div.ftv-content-hero__poster img, div.ftv-content-hero__description,
 *    a.ftv-content-chip--genre / --category / --quality
 *  - Watch servers: #watch .ftv-watch-tabs button.ftv-watch-tab[data-server-url] + active signed
 *    iframe.ftv-player-iframe[src] (with ftv_exp & ftv_sig, referrerpolicy="origin")
 *  - Download servers: .ftv-download-list article.ftv-download-server
 *
 * Guessed / needs live-site check (not present in the three saved HTML files):
 *  - Archive (/latest-movies/, /latest-series/, /latest-episodes/, /category/...) & /search/?q=
 *    card markup and pagination links (page/N/ vs ?page=N)
 *  - Series & episode page episode-list DOM (.ftv-episodes-list, .ftv-season-episodes, etc.)
 */
object FiveTvParser {
    enum class Kind { MOVIE, SERIES, ANIME, ASIAN_DRAMA }

    data class Card(
        val title: String,
        val url: String,
        val poster: String?,
        val year: Int?,
        val quality: String?,
        val type: Kind
    )

    data class EpisodeItem(
        val url: String,
        val name: String,
        val season: Int,
        val episode: Int
    )

    data class Detail(
        val title: String,
        val poster: String?,
        val backdrop: String?,
        val plot: String?,
        val year: Int?,
        val tags: List<String>,
        val kind: Kind,
        val episodes: List<EpisodeItem>
    )

    data class ServerItem(
        val url: String,
        val name: String,
        val qualityLabel: String,
        val quality: Int,
        val isVipLocked: Boolean,
        val serverId: Long = 0L
    )

    data class DownloadItem(
        val url: String,
        val name: String,
        val qualityLabel: String,
        val quality: Int,
        val dataId: Long = 0L
    )

    private val OBJECT_ID_RE = Regex(""""objectId"\s*:\s*(\d+)""")
    private val ACCESS_HOST_RE = Regex("""^https://(?:71stream\.one|ult4vid\.one|ultra4vid\.cam)/""", RegexOption.IGNORE_CASE)

    /** result.data.url from the admin-ajax reply, e.g. {"success":true,"data":{"url":"https:\/\/..."}}. */
    fun accessUrlFromJson(json: String): String? {
        if (!Regex(""""success"\s*:\s*true""").containsMatchIn(json)) return null
        val u = Regex(""""url"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1) ?: return null
        return u.replace("\\/", "/").replace("\\u0026", "&").takeIf { it.startsWith("http") }
    }

    /** window.FTV_SERVER_FRONTEND.objectId from the page's inline script. */
    fun objectId(html: String): Long? = OBJECT_ID_RE.find(html)?.groupValues?.get(1)?.toLongOrNull()

    /** Hosts whose watch URL must be exchanged via admin-ajax (ftv_71_access_url) for a signed one. */
    fun needsAccessUrl(url: String): Boolean = ACCESS_HOST_RE.containsMatchIn(url)

    private val BACKDROP_RE = Regex("""url\(['"]?(https?://[^'")]+)['"]?\)""", RegexOption.IGNORE_CASE)
    private val QUALITY_NUM_RE = Regex("""\b(2160|1080|720|480|360|240)p?\b""", RegexOption.IGNORE_CASE)
    private val YEAR_RE = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val SLUG_SXE_RE = Regex("""-(\d+)x(\d+)/?$""", RegexOption.IGNORE_CASE)
    private val SLUG_EP_RE = Regex("""-(\d+)/?$""")
    private val SEASON_AR_RE = Regex("""الموسم\s*(\d+)""")
    private val EP_AR_RE = Regex("""الحلقة\s*(\d+)""")
    private val AD_IFRAME_RE = Regex("""(agl111\.pro|xbeat\.space|agl006\.host|doubleclick|googlesyndication|^blob:)""", RegexOption.IGNORE_CASE)

    fun parseQuality(text: String): Int {
        QUALITY_NUM_RE.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return when {
            text.contains("4K", ignoreCase = true) || text.contains("UHD", ignoreCase = true) -> 2160
            text.contains("CAM", ignoreCase = true) -> 480
            text.contains("FHD", ignoreCase = true) -> 1080
            // "WEB-DL" / "HD" / "متعدد الجودات" do not name a resolution: leave unknown (0).
            else -> 0
        }
    }

    private fun resolveHref(el: Element, attr: String, baseUrl: String): String {
        val raw = el.attr(attr).trim()
        if (raw.isEmpty() || raw.startsWith("#") || raw.startsWith("javascript:", ignoreCase = true)) return ""
        return when {
            raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/") -> "${baseUrl.trimEnd('/')}$raw"
            else -> el.absUrl(attr).ifBlank { "${baseUrl.trimEnd('/')}/$raw" }
        }
    }

    private fun imgSrc(img: Element?, baseUrl: String): String? {
        if (img == null) return null
        val a: String = resolveHref(img, "src", baseUrl)
        val r: String = if (a.isNotBlank()) a else resolveHref(img, "data-src", baseUrl)
        return if (r.isBlank()) null else r
    }

    private fun iframeSrc(f: Element?, baseUrl: String): String? =
        if (f == null) null else resolveHref(f, "src", baseUrl)

    private fun inferKind(url: String, categoryText: String): Kind {
        val cat = categoryText.trim()
        return when {
            url.contains("/movie/", ignoreCase = true) -> Kind.MOVIE
            cat.contains("أنمي") || cat.contains("انمي") -> Kind.ANIME
            cat.contains("الكورية") || cat.contains("الصينية") || cat.contains("التايوانية") ||
                cat.contains("اليابانية") || cat.contains("الأسيوية") || cat.contains("الفلبينية") ||
                cat.contains("اسيوي") -> Kind.ASIAN_DRAMA
            url.contains("/series/", ignoreCase = true) || url.contains("/episode/", ignoreCase = true) -> Kind.SERIES
            else -> Kind.MOVIE
        }
    }

    /** Parse listing cards from homepage, archive, or search pages. */
    fun parseCards(doc: Document, baseUrl: String): List<Card> {
        val out = linkedMapOf<String, Card>()

        // 1. Fixture-verified poster cards (movies, series, anime, Asian shows).
        for (art in doc.select("article.ftv-home-poster-card")) {
            val link = art.selectFirst("a.ftv-home-poster-card__title")
                ?: art.selectFirst("a.ftv-home-poster-card__image")
                ?: continue
            val url = resolveHref(link, "href", baseUrl)
            if (url.isBlank()) continue
            val img = art.selectFirst("a.ftv-home-poster-card__image img")
            val title = art.selectFirst("a.ftv-home-poster-card__title")?.text()?.trim()
                ?.ifBlank { null } ?: img?.attr("alt")?.trim().orEmpty()
            if (title.isBlank()) continue
            val poster = imgSrc(img, baseUrl)
            val year = art.selectFirst(".ftv-poster-badge--year")?.text()?.trim()?.toIntOrNull()
                ?: YEAR_RE.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val category = art.selectFirst(".ftv-poster-badge--category")?.text().orEmpty()
            val quality = art.selectFirst(".ftv-poster-badge--quality")?.text()?.trim()?.ifBlank { null }
            out.putIfAbsent(url, Card(title, url, poster, year, quality, inferKind(url, category)))
        }

        // 2. Fixture-verified latest-episode cards.
        for (art in doc.select("article.ftv-home-episode-card")) {
            val link = art.selectFirst("a.ftv-home-episode-card__title")
                ?: art.selectFirst("a.ftv-home-episode-card__image")
                ?: continue
            val url = resolveHref(link, "href", baseUrl)
            if (url.isBlank()) continue
            val img = art.selectFirst("a.ftv-home-episode-card__image img")
            val baseTitle = art.selectFirst("a.ftv-home-episode-card__title")?.text()?.trim()
                ?.ifBlank { null } ?: img?.attr("alt")?.trim().orEmpty()
            if (baseTitle.isBlank()) continue
            val meta = art.selectFirst(".ftv-home-episode-card__meta")?.text()?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
            val title = if (meta.isNotEmpty()) "$baseTitle - $meta" else baseTitle
            val poster = imgSrc(img, baseUrl)
            out.putIfAbsent(url, Card(title, url, poster, null, null, Kind.SERIES))
        }

        // 3. Guessed fallback for /latest-* and /search/?q= if they use alternate article markup.
        if (out.isEmpty()) {
            for (art in doc.select("main article:not(.ftv-hero-slide):not(.ftv-status-row__card)")) {
                val link = art.selectFirst("a[href*=/movie/], a[href*=/series/], a[href*=/episode/]") ?: continue
                val url = resolveHref(link, "href", baseUrl)
                if (url.isBlank()) continue
                val img = art.selectFirst("img")
                val title = art.selectFirst("h2, h3, h4, [class*=title]")?.text()?.trim()?.ifBlank { null }
                    ?: img?.attr("alt")?.trim()?.ifBlank { null }
                    ?: link.text().trim()
                if (title.isBlank()) continue
                val poster = imgSrc(img, baseUrl)
                val year = YEAR_RE.find(art.text())?.groupValues?.getOrNull(1)?.toIntOrNull()
                out.putIfAbsent(url, Card(title, url, poster, year, null, inferKind(url, art.text())))
            }
        }

        return out.values.toList()
    }

    /** Parse a specific named homepage section (fallback if an archive route is unreachable). */
    fun parseHomeSection(doc: Document, headingQuery: String, baseUrl: String): List<Card> {
        val section = doc.select("section.ftv-home-section").firstOrNull { sec ->
            sec.selectFirst("h2")?.text().orEmpty().contains(headingQuery)
        } ?: return emptyList()
        val tempDoc = Document(baseUrl)
        tempDoc.body().append(section.outerHtml())
        return parseCards(tempDoc, baseUrl)
    }

    /** Guessed pagination check for archive/search pages (verify live). */
    fun hasNextPage(doc: Document, currentPage: Int): Boolean =
        doc.selectFirst("link[rel=next], a.next.page-numbers, a[rel=next], a[href*='/page/${currentPage + 1}/'], a[href*='page=${currentPage + 1}']") != null

    /** Parse movie, series, or episode detail page. */
    fun parseDetail(doc: Document, pageUrl: String, baseUrl: String): Detail {
        val title = doc.selectFirst("h1.ftv-content-hero__title")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" | ")?.trim()?.ifBlank { null }
            ?: "بدون عنوان"
        val poster = imgSrc(doc.selectFirst("div.ftv-content-hero__poster img"), baseUrl)
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
        val heroStyle = doc.selectFirst("section.ftv-content-hero")?.attr("style").orEmpty()
        val backdrop = BACKDROP_RE.find(heroStyle)?.groupValues?.getOrNull(1) ?: poster
        val plot = doc.selectFirst("div.ftv-content-hero__description")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()?.ifBlank { null }
        val year = doc.selectFirst("div.ftv-content-hero__year a")?.text()?.trim()?.toIntOrNull()
            ?: YEAR_RE.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val genres = doc.select("div.ftv-content-hero__genres a.ftv-content-chip--genre")
            .map { it.text().trim() }.filter { it.isNotBlank() }
        val categories = doc.select("div.ftv-content-hero__main-meta a.ftv-content-chip--category")
            .map { it.text().trim() }.filter { it.isNotBlank() }
        val kind = inferKind(pageUrl, categories.joinToString(" "))
        val episodes = if (pageUrl.contains("/movie/", ignoreCase = true)) {
            emptyList()
        } else {
            parseEpisodes(doc, pageUrl, baseUrl)
        }
        return Detail(title, poster, backdrop, plot, year, (genres + categories).distinct(), kind, episodes)
    }

    /**
     * Guessed episode extraction for /series/ and /episode/ pages (no saved series/episode
     * fixture was provided — verify selectors against a live series page).
     */
    private fun parseEpisodes(doc: Document, pageUrl: String, baseUrl: String): List<EpisodeItem> {
        // Fixture-verified (live series + episode pages): .ftv-season-panel[data-season-panel=N] holds
        // .ftv-episode-completion-item blocks, each with a card link whose <strong> reads "الحلقة N".
        val panelItems = linkedMapOf<String, EpisodeItem>()
        for (panel in doc.select(".ftv-season-panel")) {
            val season = panel.attr("data-season-panel").trim().toIntOrNull() ?: 1
            for (item in panel.select(".ftv-episode-completion-item")) {
                val a = item.selectFirst("a.ftv-series-episode-card[href*=/episode/], a.ftv-episode-card[href*=/episode/]")
                    ?: item.selectFirst("a[href*=/episode/]") ?: continue
                val url = resolveHref(a, "href", baseUrl)
                if (url.isBlank()) continue
                val label = item.selectFirst("strong")?.text()?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
                val epNum = EP_AR_RE.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: SLUG_EP_RE.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: (panelItems.size + 1)
                panelItems.putIfAbsent(url, EpisodeItem(url, label.ifBlank { "الحلقة $epNum" }, season, epNum))
            }
        }
        if (panelItems.isNotEmpty()) {
            return panelItems.values.sortedWith(compareBy({ it.season }, { it.episode }))
        }
        val scoped = doc.select(
            "section#episodes a[href*=/episode/], .ftv-episodes-list a[href*=/episode/], " +
                ".ftv-season-episodes a[href*=/episode/], .ftv-episodes a[href*=/episode/], " +
                "[class*=episode-list] a[href*=/episode/], [class*=episodes] a[href*=/episode/]"
        ).ifEmpty {
            doc.select("main a[href*=/episode/]")
        }

        val items = linkedMapOf<String, EpisodeItem>()
        scoped.forEachIndexed { idx, a ->
            val url = resolveHref(a, "href", baseUrl)
            if (url.isBlank()) return@forEachIndexed
            val text = a.text().replace(Regex("""\s+"""), " ").trim()
            val sxe = SLUG_SXE_RE.find(url)
            val season = SEASON_AR_RE.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: sxe?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: 1
            val epNum = EP_AR_RE.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: sxe?.groupValues?.getOrNull(2)?.toIntOrNull()
                ?: SLUG_EP_RE.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: (idx + 1)
            val name = text.takeIf { it.isNotBlank() && it.length <= 60 } ?: "الحلقة $epNum"
            items.putIfAbsent(url, EpisodeItem(url, name, season, epNum))
        }

        // If user opened a single /episode/ URL directly and no sibling list appeared, make it playable.
        if (items.isEmpty() && pageUrl.contains("/episode/", ignoreCase = true)) {
            val sxe = SLUG_SXE_RE.find(pageUrl)
            val season = sxe?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
            val epNum = sxe?.groupValues?.getOrNull(2)?.toIntOrNull()
                ?: SLUG_EP_RE.find(pageUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: 1
            items[pageUrl] = EpisodeItem(pageUrl, "الحلقة $epNum", season, epNum)
        }

        return items.values.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    /**
     * Fixture-verified watch servers from #watch:
     *  - Captures ALL button.ftv-watch-tab entries with their server name and quality label.
     *  - Captures the active signed iframe.ftv-player-iframe[src] (carrying ftv_exp & ftv_sig)
     *    and replaces the matching tab's unsigned data-server-url with the exact signed URL.
     */
    fun parseWatchServers(doc: Document, baseUrl: String): List<ServerItem> {
        val activeIframeSrc = iframeSrc(doc.selectFirst("#watch iframe.ftv-player-iframe[src]"), baseUrl)
            ?.takeIf { it.startsWith("http", ignoreCase = true) && !AD_IFRAME_RE.containsMatchIn(it) }
        val activeBase = activeIframeSrc?.substringBefore('?')?.trimEnd('/')

        val out = mutableListOf<ServerItem>()
        var matchedActive = false

        for (btn in doc.select("#watch .ftv-watch-tabs button.ftv-watch-tab, button.ftv-watch-tab[data-server-url]")) {
            val rawUrl = resolveHref(btn, "data-server-url", baseUrl)
            val isVip = btn.attr("data-server-vip").trim() == "1"
            val name = btn.selectFirst("strong")?.text()?.trim()?.ifBlank { null }
                ?: btn.text().trim().take(30).ifBlank { "Server" }
            val qLabel = btn.selectFirst("small")?.text()?.trim().orEmpty()
            val quality = parseQuality("$qLabel $rawUrl")

            if (rawUrl.isBlank()) continue
            val tabBase = rawUrl.substringBefore('?').trimEnd('/')
            val finalUrl = if (activeBase != null && tabBase.equals(activeBase, ignoreCase = true)) {
                matchedActive = true
                activeIframeSrc
            } else {
                rawUrl
            }
            out += ServerItem(finalUrl, name, qLabel, quality, isVip, btn.attr("data-server-id").trim().toLongOrNull() ?: 0L)
        }

        // If the active signed iframe wasn't in the tabs (e.g. single-server page), include it first.
        if (activeIframeSrc != null && !matchedActive) {
            out.add(0, ServerItem(activeIframeSrc, "Main Player", "", 0, false))
        }

        return out.distinctBy { it.url }
    }

    /**
     * Fixture-verified download servers from .ftv-download-list article.ftv-download-server.
     * Preserves every host and its quality label (e.g. "1080p", "متعدد الجودات").
     */
    fun parseDownloadServers(doc: Document, baseUrl: String): List<DownloadItem> {
        val out = linkedMapOf<String, DownloadItem>()
        for (row in doc.select(".ftv-download-list article.ftv-download-server, article.ftv-download-server")) {
            val a = row.selectFirst("a.ftv-download-server__button[href], a[href]") ?: continue
            val url = resolveHref(a, "href", baseUrl)
            if (!url.startsWith("http", ignoreCase = true)) continue
            val name = row.selectFirst(".ftv-download-server__info strong")?.text()?.trim()?.ifBlank { null }
                ?: runCatching { java.net.URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("Download")
            val qLabel = row.selectFirst(".ftv-download-server__info small")?.text()?.trim().orEmpty()
            val quality = parseQuality("$qLabel $url")
            out.putIfAbsent(url, DownloadItem(url, name, qLabel, quality, a.attr("data-71-download-id").trim().toLongOrNull() ?: 0L))
        }
        return out.values.toList()
    }
}



package com.example

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Pure HTML parsing for MyCima, kept free of network calls so it can be
 * unit tested. v40: dual template.
 *
 *  - WECIMA template (mycima.house, mycima.gdn): WordPress theme with
 *    div.Grid--WecimaPosts / div.GridItem cards, posters in
 *    data-lazy-style, detail Title--Content--Single-begin + EpisodesList,
 *    servers as li[data-watch] (older hosts used button.mc-server-btn).
 *  - MELODY template (maycima.co): PHP Melody theme with
 *    div.pm-video-thumb cards linking to watch.php?vid= (movies/episodes)
 *    or series.php?mita_series= (series), watch pages with an
 *    embed.php iframe, series pages with mita-season-panel episode links.
 *
 * detect() decides per page, so a host that switches template (like
 * wecimas.live did in Nov 2026) no longer returns 0 cards silently: the
 * Melody branch parses it instead. Every function is defensive: unknown
 * or empty HTML yields empty results, never an exception.
 */
object MyCimaParser {
    // Listings live in div.Grid--WecimaPosts; search results live in
    // div.BlocksHolder instead (same GridItem cards, different container).
    const val CARD = "div.Grid--WecimaPosts div.GridItem, div.BlocksHolder div.GridItem"

    /** One Melody video/series card. The <li> wrapper holds the same card. */
    const val MELODY_CARD = "div.pm-video-thumb"

    enum class Kind { MOVIE, SERIES, ANIME }

    enum class Template { WECIMA, MELODY, UNKNOWN }

    data class Card(val title: String, val url: String, val poster: String?, val year: Int?, val type: Kind)
    data class Ep(val url: String, val name: String, val number: Int)
    data class Detail(
        val title: String, val year: Int?, val poster: String?, val plot: String?,
        val episodes: List<Ep>, val isAnime: Boolean
    )

    private val noise = Regex("مشاهدة|مترجمة|مترجم|اون لاين")

    fun firstInt(s: String): Int? = Regex("""\d+""").find(s)?.value?.toIntOrNull()

    private fun clean(full: String, year: Int?): String =
        full.replace(if (year != null) "($year)" else "", "").replace(noise, "").trim()

    /** Which template served this page. Checked in this order because a
     * Wecima page never contains pm-video-thumb, while a Melody page never
     * contains Grid--WecimaPosts. */
    fun detect(doc: Document): Template = when {
        doc.selectFirst("div.Grid--WecimaPosts, div.BlocksHolder") != null -> Template.WECIMA
        doc.selectFirst("div.pm-video-thumb") != null -> Template.MELODY
        else -> Template.UNKNOWN
    }

    private val urlInStyle = Regex("""url\(["']?(https?://[^"')]+)""")

    // On mycima.house the poster lives in data-lazy-style="--image: url("...");"
    // (older wecimas.live used data-src / style background-image instead).
    private fun posterFrom(el: Element): String? {
        val bg = el.selectFirst("span.BG--GridItem")
        urlInStyle.find(bg?.attr("data-lazy-style").orEmpty())?.groupValues?.getOrNull(1)?.let { return it }
        urlInStyle.find(bg?.attr("style").orEmpty())?.groupValues?.getOrNull(1)?.let { return it }
        bg?.attr("data-src")?.ifBlank { null }?.let { return it }
        return el.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.ifBlank { null }
    }

    fun card(el: Element): Card? {
        val a = el.selectFirst("div.Thumb--GridItem a") ?: return null
        val href = a.attr("href")
        if (href.isBlank()) return null
        val full = a.attr("title").ifBlank { a.selectFirst("strong")?.text().orEmpty() }
        if (full.isBlank()) return null
        val year = firstInt(full)
        val poster = posterFrom(el)
        val kind = el.selectFirst("span.mc-card-type")?.text()
            ?: el.selectFirst("strong small")?.text().orEmpty()
        val type = when {
            kind.contains("مسلسل") -> Kind.SERIES
            kind.contains("فيلم") -> Kind.MOVIE
            href.contains("/movies/") -> Kind.MOVIE
            href.contains("/tvshows/") || href.contains("/series/") || href.contains("/episodes/") -> Kind.SERIES
            full.contains("انمي") || full.contains("أنمي") -> Kind.ANIME
            full.contains("مسلسل") -> Kind.SERIES
            full.contains("فيلم") -> Kind.MOVIE
            else -> Kind.SERIES
        }
        return Card(clean(full, year), href, poster, year, type)
    }

    /** One Melody card. `el` is div.pm-video-thumb. The link is either a
     * watch.php?vid= video (movie or episode) or a
     * series.php?mita_series= series page; the caption holds the same
     * title, so the thumb alone is enough. */
    fun cardMelody(el: Element): Card? {
        val a = el.selectFirst("a[href*=watch.php?vid=], a[href*=series.php?mita_series=]") ?: return null
        val href = a.attr("abs:href").ifBlank { a.attr("href") }
        if (href.isBlank()) return null
        val full = a.attr("title").ifBlank {
            el.parent()?.selectFirst("div.caption h3 a")?.text().orEmpty()
        }.ifBlank { el.selectFirst("img")?.attr("alt").orEmpty() }
        if (full.isBlank()) return null
        val year = firstInt(full)
        val poster = el.selectFirst("img")?.attr("abs:src")?.ifBlank { null }
            ?: el.selectFirst("img")?.attr("src")?.ifBlank { null }
            ?: el.selectFirst("img")?.attr("data-src")?.ifBlank { null }
        val type = when {
            href.contains("series.php") -> Kind.SERIES
            full.contains("انمي") || full.contains("أنمي") -> Kind.ANIME
            full.contains("مسلسل") || full.contains("الحلقة") -> Kind.SERIES
            full.contains("فيلم") -> Kind.MOVIE
            else -> Kind.MOVIE
        }
        return Card(clean(full, year), href, poster, year, type)
    }

    fun detail(doc: Document): Detail {
        val raw = doc.selectFirst("div.Title--Content--Single-begin h1")?.text()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: "بدون عنوان"
        val year = firstInt(raw)
        // Prefer the real poster: on mycima.house og:image is just the site
        // favicon, while meta thumbnailUrl holds the title poster.
        val poster = doc.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
                ?.takeUnless { it.contains("favicon", ignoreCase = true) }
        val plot = doc.selectFirst("div.StoryMovieContent")?.text()
            ?: doc.selectFirst("div.PostItemContent")?.text()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
        val links = doc.select("div.Seasons--Episodes div.EpisodesList a").distinctBy { it.attr("href") }
        val eps = links.mapIndexed { i, el ->
            val name = el.selectFirst("episodetitle")?.text()?.trim()?.ifBlank { null } ?: el.attr("title").trim()
            Ep(el.attr("href"), name, firstInt(name) ?: (i + 1))
        }.sortedBy { it.number }
        return Detail(clean(raw, year), year, poster, plot, eps, raw.contains("انمي") || raw.contains("أنمي"))
    }

    /** Melody detail. A watch.php page is one video (movie or episode):
     * title/poster from og:* tags, plot from the description block,
     * no episode list. A series.php page lists its episodes in
     * mita-season-panel links; its title is the series name. */
    fun detailMelody(doc: Document): Detail {
        val raw = doc.selectFirst("meta[property=og:title]")?.attr("content")?.ifBlank { null }
            ?: doc.selectFirst("title")?.text()?.substringBefore(" - ")?.ifBlank { null }
            ?: "بدون عنوان"
        val year = firstInt(raw)
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
        val plot = doc.selectFirst("div[itemprop=description]")?.text()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.ifBlank { null }
        val links = doc.select("div.mita-season-panel a[href*=watch.php?vid=]")
            .distinctBy { it.attr("abs:href").ifBlank { it.attr("href") } }
        val eps = links.mapIndexed { i, el ->
            val href = el.attr("abs:href").ifBlank { el.attr("href") }
            val name = el.attr("title").trim().ifBlank { "الحلقة ${i + 1}" }
            Ep(href, name, firstInt(name) ?: (i + 1))
        }.sortedBy { it.number }
        return Detail(clean(raw, year), year, poster, plot, eps, raw.contains("انمي") || raw.contains("أنمي"))
    }

    /** This site's own server embeds, in page order, http(s) only, de-duplicated.
     * mycima.house lists them as li[data-watch]; older wecimas.live used
     * button.mc-server-btn[data-url]. Both are accepted. Melody embed.php
     * iframes are included too, so the union works on either template. */
    fun servers(doc: Document): List<String> =
        (doc.select("li[data-watch], button.mc-server-btn[data-url]").map {
            it.attr("data-watch").ifBlank { it.attr("data-url") }.trim()
        } + serversMelody(doc)).filter { it.startsWith("http") }.distinct()

    /** Direct download servers ("سيرفرات التحميل"): links with
     * secure_stream= in the Download section. Each URL 302-redirects
     * (WordPress) to the direct mp4 on the CDN - the player follows
     * the redirect, so the link is returned as-is. The label is
     * "تحميل مباشر <resolution>" when present ("720p HD" live).
     * NOTE: for Ebenezer this mp4 is byte-identical to the edn watch
     * mp4 (same ETag + Content-Length) - it is the same file served
     * from /download/ instead of /watch/, i.e. a fallback mirror,
     * not a different encode. It is still returned: it is a server
     * the site itself lists, and it plays even if /watch/ ever fails. */
    fun downloadLinks(doc: Document): List<Pair<String, String>> =
        doc.select("a[href*=secure_stream]").mapNotNull { el ->
            val url = el.attr("abs:href").ifBlank { el.attr("href") }.trim()
            if (!url.startsWith("http")) return@mapNotNull null
            val quality = el.selectFirst("quality")?.text()?.trim().orEmpty()
            val res = el.selectFirst("resolution")?.text()?.trim().orEmpty()
            val label = listOf(quality, res).filter { it.isNotBlank() }
                .joinToString(" ").ifBlank { "تحميل مباشر" }
            url to label
        }.distinctBy { it.first }

    /** Melody servers: the watch page embeds one player iframe,
     * embed.php?vid=... . The provider then fetches that page and tries
     * the inner third-party iframe as well. Best-effort: the inner host
     * changes per video and Cloudstream may not have an extractor for it,
     * so loadLinks can still return false for a Melody video. */
    fun serversMelody(doc: Document): List<String> =
        doc.select("iframe[src*=embed.php]").map {
            it.attr("abs:src").ifBlank { it.attr("src") }.trim()
        }.filter { it.startsWith("http") }.distinct()

    /** Inner player URL of a Melody embed.php page (one iframe). Pure
     * parsing; the provider fetches the page. Empty when not an embed page. */
    fun melodyEmbedInner(doc: Document): String? =
        doc.selectFirst("iframe[src]")?.attr("abs:src")?.ifBlank { null }
            ?: doc.selectFirst("iframe[src]")?.attr("src")?.ifBlank { null }

    fun hasNext(doc: Document): Boolean = doc.selectFirst("link[rel=next]") != null ||
        doc.selectFirst("a.next.page-numbers") != null

    /** Melody pagination is ?page=N (movies.php, all-series.php,
     * search.php). True when a link to the next page number exists. */
    fun hasNextMelody(doc: Document, page: Int): Boolean =
        doc.selectFirst("a[href*=\"page=${page + 1}\"]") != null
}

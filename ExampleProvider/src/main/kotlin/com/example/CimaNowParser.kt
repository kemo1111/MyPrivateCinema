package com.example

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Pure HTML parsing for Cima Now (cimanow.cc), kept free of network
 * calls so it can be unit tested.
 *
 * Site template (verified live 2026-11-28, and against real HTML from
 * a July 2026 browser session):
 *
 *  - WordPress, custom theme "Cima Now New", RTL Arabic. The landing
 *    page at / is a marketing page; the catalog lives at /home/ and
 *    /الاحدث/ and /category/<slug>/.
 *  - Listing cards come in two shapes on the same pages:
 *      1. Slider: main-slider div.owl-head div.item > article, title
 *         from picture img[alt], URL from a.shine[href] (or picture
 *         a[href]), poster from figure img[src] (the -كلين cover).
 *      2. Grid: div.owl-body > a, one <a> per card, with
 *         li[aria-label=title] (own text, genre in a nested <em>),
 *         li[aria-label=year], li[aria-label=tab] (category, season,
 *         مترجم/مدبلج), li[aria-label=episode] ("الحلقة 08"),
 *         poster in img.lazy[data-src] (src is a loading.svg
 *         placeholder - never use it).
 *    /home/ has 9 slider articles + 17 owl-body rows (114 grid cards
 *    in the July sample); /الاحدث/ and /category/ pages use the same
 *    grid. Search (/?s=) uses the same grid.
 *  - Movies live at /<slug>/, series at /selary/<slug>/. Detail:
 *    title from og:title (h1 fallback), poster from og:image,
 *    plot from li[aria-label=story] p (og:description fallback),
 *    year from a[href*=/release-year/], category from the first
 *    a[href*=/category/], cast from a[href*=/actor/].
 *    Series pages list episodes (الحلقات) - episode links are plain
 *    <a> to /<series>-الحلقة-N-.../ pages.
 *  - The "شاهد وحمل الان" button is NOT a direct watch link: it
 *    points at rm.freex2line.online/loadon/?link=<base64>, whose
 *    value decodes to <detail-url>watching/ (see CimaNowWatch).
 *
 * Every function is defensive: unknown or empty HTML yields empty
 * results, never an exception.
 */
object CimaNowParser {
    /** Grid cards: one direct-child <a> per card inside a row. */
    const val GRID_CARD = "div.owl-body > a"

    /** Slider cards: one <article> per featured title. */
    const val SLIDER_CARD = "main-slider div.owl-head div.item > article"

    enum class Kind { MOVIE, SERIES }

    data class Card(
        val title: String,
        val url: String,
        val poster: String?,
        val year: Int?,
        val type: Kind
    )

    data class Ep(val url: String, val name: String, val number: Int)

    data class Detail(
        val title: String,
        val year: Int?,
        val poster: String?,
        val plot: String?,
        val episodes: List<Ep>,
        val isSeries: Boolean
    )

    private fun firstInt(s: String): Int? =
        Regex("""\d{4}""").find(s)?.value?.toIntOrNull()

    private val noise = Regex("مشاهدة|مترجمة|مترجم|اون لاين|اونلاين")

    private fun cleanTitle(raw: String, year: Int?): String {
        var t = raw.trim()
        if (year != null) t = t.replace("($year)", "").replace(year.toString(), "").trim()
        // Titles arrive as "فيلم X 2026 مترجم" / "مسلسل Y" - strip the
        // leading kind word and the trailing مترجم/مدبلج marker only
        // when they are separate words, keep the real name intact.
        t = t.replace(noise, "").trim()
        return t.trim(' ', '-', '–', '|')
    }

    private fun posterFrom(img: Element?): String? {
        if (img == null) return null
        val lazy = img.attr("data-src").trim()
        if (lazy.isNotBlank() && !lazy.contains("loading.svg")) return lazy
        val src = img.attr("src").trim()
        if (src.isNotBlank() && !src.contains("loading.svg")) return src
        return null
    }

    /** One grid card (div.owl-body > a). Null when it has no title
     * or no usable URL. */
    fun card(a: Element): Card? {
        val href = a.attr("href").trim()
        if (href.isBlank() || href.startsWith("#") || href.contains("/news/")) return null
        val titleEl = a.selectFirst("li[aria-label=title]")
        val rawTitle = titleEl?.ownText()?.trim()
            ?: a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
        if (rawTitle.isBlank()) return null
        val year = a.selectFirst("li[aria-label=year]")?.text()?.let { firstInt(it) }
            ?: firstInt(rawTitle)
        val tabs = a.select("li[aria-label=tab]").map { it.text().trim() }
        val category = tabs.firstOrNull().orEmpty()
        val isSeries = href.contains("/selary/") ||
            category.contains("مسلسل") || category.contains("مسلسلات") ||
            category.contains("برامج") || category.contains("رمضان") ||
            a.selectFirst("li[aria-label=episode]") != null
        val poster = posterFrom(a.selectFirst("img.lazy[data-src]"))
            ?: posterFrom(a.selectFirst("img"))
        return Card(
            cleanTitle(rawTitle, year), href, poster, year,
            if (isSeries) Kind.SERIES else Kind.MOVIE
        )
    }

    /** One slider card (main-slider article). */
    fun sliderCard(article: Element): Card? {
        val link = article.selectFirst("a.shine[href]")?.attr("href")?.trim()
            ?: article.selectFirst("picture a[href]")?.attr("href")?.trim()
            ?: return null
        if (link.isBlank()) return null
        val rawTitle = article.selectFirst("picture img")?.attr("alt")?.trim()
            ?: article.selectFirst("li[aria-label=title]")?.ownText()?.trim()
            ?: return null
        if (rawTitle.isBlank()) return null
        val year = article.selectFirst("a[href*=release-year]")?.text()?.let { firstInt(it) }
            ?: firstInt(rawTitle)
        val category = article.selectFirst("li a[href*=category]")?.text().orEmpty()
        val isSeries = link.contains("/selary/") ||
            category.contains("مسلسل") || category.contains("مسلسلات")
        val poster = posterFrom(article.selectFirst("figure img"))
            ?: posterFrom(article.selectFirst("picture img"))
        return Card(
            cleanTitle(rawTitle, year), link, poster, year,
            if (isSeries) Kind.SERIES else Kind.MOVIE
        )
    }

    /** All cards on a listing page, slider first, then grid rows,
     * de-duplicated by URL. News items (/news/) are excluded. */
    fun cards(doc: Document): List<Card> {
        val out = linkedMapOf<String, Card>()
        doc.select(SLIDER_CARD).mapNotNull { sliderCard(it) }
            .forEach { out[it.url] = it }
        doc.select(GRID_CARD).mapNotNull { card(it) }
            .forEach { out[it.url] = it }
        return out.values.toList()
    }

    /** WordPress pagination: a link to page N+1, or a "next" link. */
    fun hasNext(doc: Document, page: Int): Boolean {
        if (doc.selectFirst("a[href$=\"/page/${page + 1}/\"], a[href*=\"/page/${page + 1}/\"][href]") != null) return true
        if (doc.selectFirst("a.next, link[rel=next]") != null) return true
        // /الاحدث/ and category pages render a numbered pager
        // (1 2 3 … N); a link to the next number means more pages.
        return doc.select("a.page-numbers, .pagination a, nav.pagination a")
            .any { it.text().trim() == (page + 1).toString() }
    }

    fun detail(doc: Document, url: String): Detail {
        val rawTitle = (doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("title")?.text()?.trim()
            ?: "بدون عنوان")
            .substringBefore(" | ").trim()
        val year = doc.selectFirst("a[href*=release-year]")?.text()?.let { firstInt(it) }
            ?: firstInt(rawTitle)
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
            ?: posterFrom(doc.selectFirst("article picture img"))
        val plot = doc.selectFirst("li[aria-label=story] p")?.text()?.trim()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()?.ifBlank { null }
        val category = doc.selectFirst("article li a[href*=category]")?.text().orEmpty()
        val isSeries = url.contains("/selary/") ||
            category.contains("مسلسل") || category.contains("مسلسلات") ||
            doc.selectFirst("a[href*=selary]") != null ||
            doc.text().contains("الحلقات")
        val episodes = episodes(doc)
        return Detail(cleanTitle(rawTitle, year), year, poster, plot, episodes, isSeries)
    }

    /** Episode links on a series page. The site renders them as
     * plain links (verified live: "الموسم 1 (9 حلقة)", "الحلقات (9)");
     * several container spellings are accepted. Numbers come from
     * the link text ("الحلقة 9") or, failing that, list order. */
    fun episodes(doc: Document): List<Ep> {
        val links = doc.select(
            "div.episodes-list a, ul.episodes a, div.season-episode a, " +
                ".episode-item a, div.episode a"
        )
        val out = linkedMapOf<String, Ep>()
        links.forEachIndexed { i, el ->
            val href = el.attr("href").trim()
            if (href.isBlank()) return@forEachIndexed
            val name = el.text().trim().ifBlank { "الحلقة ${i + 1}" }
            val number = Regex("""\d+""").find(name)?.value?.toIntOrNull() ?: (i + 1)
            out[href] = Ep(href, name, number)
        }
        return out.values.sortedBy { it.number }
    }

    /** The "شاهد وحمل الان" / "شاهد الحلقة" button: a freex2line
     * shortlink whose ?link= base64 value decodes to the
     * <detail-url>watching/ URL. Null when the page has no such
     * button (e.g. a premium-only title). */
    fun watchLink(doc: Document): String? {
        val a = doc.selectFirst("a.shine[href*=freex2line]")
            ?: doc.selectFirst("a[href*=freex2line]")
            ?: return null
        return a.attr("href").trim().takeIf { it.isNotBlank() }
    }
}

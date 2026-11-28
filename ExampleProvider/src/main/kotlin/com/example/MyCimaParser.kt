package com.example

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Pure HTML parsing for mycima.house (Wecima theme), kept free of network calls so it can be unit tested. */
object MyCimaParser {
    // Listings live in div.Grid--WecimaPosts; search results live in
    // div.BlocksHolder instead (same GridItem cards, different container).
    const val CARD = "div.Grid--WecimaPosts div.GridItem, div.BlocksHolder div.GridItem"

    enum class Kind { MOVIE, SERIES, ANIME }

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

    /** This site's own server embeds, in page order, http(s) only, de-duplicated.
     * mycima.house lists them as li[data-watch]; older wecimas.live used
     * button.mc-server-btn[data-url]. Both are accepted. */
    fun servers(doc: Document): List<String> =
        doc.select("li[data-watch], button.mc-server-btn[data-url]").map {
            it.attr("data-watch").ifBlank { it.attr("data-url") }.trim()
        }.filter { it.startsWith("http") }.distinct()

    fun hasNext(doc: Document): Boolean = doc.selectFirst("link[rel=next]") != null ||
        doc.selectFirst("a.next.page-numbers") != null
}

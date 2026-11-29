package com.example

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure parsing for Cima Club (cimaclub4u.com), kept free of network
 * calls so it can be unit tested.
 *
 * What the site actually is (verified live 2026-11-28):
 *  - A TMDB front-end. All metadata comes from api.themoviedb.org and
 *    all playback comes from 7 embed hosts built from the TMDB id
 *    (see embedSources() below - same list and order as the site's own
 *    js/api.min.js getAllEmbedSources: SmashyStream, 2embed, VidLink,
 *    Videasy, VidSrc.me, VidSrc.to, MultiEmbed).
 *  - The site's TMDB API key is embedded in its public JS, so this
 *    provider deliberately does NOT call TMDB: the key is not ours to
 *    redistribute, and the provider must work without it.
 *  - What IS server-rendered (no key needed): the 8 category pages
 *    (/ar/movies, /ar/series, /ar/arabic-movies, /ar/foreign-movies,
 *    /ar/turkish-series, /ar/indian-series, /ar/korean-series,
 *    /ar/foreign-series), 20 real cards each. Pagination is JS-only:
 *    ?page=2 returns the exact same 20 cards, so hasNext is false.
 *  - Detail pages (/movie?id=.. / /series?id=..) are JS shells
 *    ("جاري التحميل..." + an empty iframe): no title/plot/episodes in
 *    the HTML. So load() reads title/poster/year from the URL itself -
 *    the provider appends cc_title / cc_poster / cc_year params when
 *    it builds SearchResponse URLs (the site ignores extra params).
 *    Plot is not available without TMDB, so it stays null.
 *  - Series episodes come from TVMaze (api.tvmaze.com, free, no key):
 *    search the show by its Latin title, then /shows/{id}/episodes.
 *    Arabic-only titles (e.g. المؤسس عثمان) have no Latin match, so
 *    those series fall back to a single S1E1 entry - the same episode
 *    the site itself auto-plays first.
 */
object CimaClubParser {
    const val CARD = "a.card"

    enum class Kind { MOVIE, SERIES }

    data class Card(
        val tmdbId: String,
        val title: String,
        val slug: String,
        val url: String,
        val poster: String?,
        val year: Int?,
        val rating: String?,
        val type: Kind
    )

    data class EpisodeInfo(val season: Int, val number: Int, val name: String?)

    /** One card (a.card): title/year/rating/poster from the card, TMDB
     * id + slug from the href (/movie?id=1726&slug=آيرون-مان). The
     * badge (فيلم / مسلسل) decides the type. */
    fun card(el: Element): Card? {
        val href = el.attr("href").trim()
        if (href.isBlank()) return null
        val tmdbId = Regex("""[?&]id=(\d+)""").find(href)?.groupValues?.getOrNull(1) ?: return null
        val slug = Regex("""[?&]slug=([^&]+)""").find(href)?.groupValues?.getOrNull(1) ?: "watch"
        val title = el.selectFirst(".card-title")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val year = el.selectFirst(".card-year")?.text()?.trim()?.toIntOrNull()
        val rating = el.selectFirst(".card-rating")?.text()?.trim()?.takeIf { it.isNotBlank() }
        val poster = el.selectFirst(".card-poster img")?.attr("src")?.trim()?.takeIf { it.startsWith("http") }
        val type = when (el.selectFirst(".badge-type")?.text()?.trim()) {
            "مسلسل" -> Kind.SERIES
            else -> if (href.contains("/series?")) Kind.SERIES else Kind.MOVIE
        }
        return Card(tmdbId, title, slug, href, poster, year, rating, type)
    }

    fun cards(doc: Document): List<Card> =
        try {
            doc.select(CARD).mapNotNull { card(it) }.distinctBy { it.tmdbId }
        } catch (_: Exception) {
            emptyList()
        }

    // ------------------------------------------------------------------
    // SearchResponse URLs: the canonical site URL plus the metadata
    // load() needs (the detail page itself has none of it).
    // ------------------------------------------------------------------

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }

    /** Canonical site URL for a card, with cc_* metadata attached. */
    fun detailUrl(base: String, c: Card): String {
        val kind = if (c.type == Kind.SERIES) "series" else "movie"
        val sb = StringBuilder("$base/$kind?id=${c.tmdbId}&slug=${enc(c.slug)}")
        sb.append("&cc_title=${enc(c.title)}")
        c.poster?.let { sb.append("&cc_poster=${enc(it)}") }
        c.year?.let { sb.append("&cc_year=$it") }
        return sb.toString()
    }

    data class DetailUrl(
        val tmdbId: String,
        val isSeries: Boolean,
        val slug: String,
        val title: String?,
        val poster: String?,
        val year: Int?,
        val season: Int,
        val episode: Int
    )

    /** Parse a provider URL back: id, type, slug, cc_* metadata and an
     * optional season/episode (episode URLs carry &season=N&episode=M). */
    fun parseDetailUrl(url: String): DetailUrl? {
        val tmdbId = Regex("""[?&]id=(\d+)""").find(url)?.groupValues?.getOrNull(1) ?: return null
        val isSeries = url.contains("/series?") || url.contains("/series&id=")
        val slug = Regex("""[?&]slug=([^&]+)""").find(url)?.groupValues?.getOrNull(1)?.let { dec(it) } ?: "watch"
        val title = Regex("""[?&]cc_title=([^&]+)""").find(url)?.groupValues?.getOrNull(1)?.let { dec(it) }
        val poster = Regex("""[?&]cc_poster=([^&]+)""").find(url)?.groupValues?.getOrNull(1)?.let { dec(it) }
        val year = Regex("""[?&]cc_year=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val season = Regex("""[?&]season=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val episode = Regex("""[?&]episode=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        return DetailUrl(tmdbId, isSeries, slug, title, poster, year, season, episode)
    }

    /** Title from a slug: "black-mirror" -> "Black Mirror",
     * "آيرون-مان" -> "آيرون مان". Falls back to cc_title when the
     * slug is the site's placeholder ("watch"). */
    fun titleFromSlug(slug: String, fallback: String?): String {
        if (slug.isBlank() || slug == "watch") return fallback?.takeIf { it.isNotBlank() } ?: "Cima Club"
        val words = slug.replace('-', ' ').split(' ').filter { it.isNotBlank() }
        val titled = words.joinToString(" ") { w ->
            if (w.any { it in 'a'..'z' || it in 'A'..'Z' }) w.replaceFirstChar { it.uppercase() } else w
        }
        return titled.ifBlank { fallback ?: "Cima Club" }
    }

    /** Latin title for TVMaze lookup: the slug de-slugified, or null
     * when the slug has no Latin letters (Arabic-only titles). */
    fun latinTitle(slug: String): String? {
        if (slug.isBlank() || slug == "watch") return null
        val t = titleFromSlug(slug, null)
        return t.takeIf { it.any { ch -> ch in 'a'..'z' || ch in 'A'..'Z' } }
    }

    // ------------------------------------------------------------------
    // Embed servers: the site's own 7 sources, same order as
    // js/api.min.js getAllEmbedSources (Server 1..7 on the site).
    // ------------------------------------------------------------------

    data class Embed(val label: String, val url: String)

    fun embedSources(tmdbId: String, isSeries: Boolean, season: Int = 1, episode: Int = 1): List<Embed> {
        return if (!isSeries) listOf(
            Embed("SmashyStream", "https://embed.smashystream.com/playere.php?tmdb=$tmdbId"),
            Embed("2Embed", "https://www.2embed.cc/embed/$tmdbId"),
            Embed("VidLink", "https://vidlink.pro/movie/$tmdbId"),
            Embed("Videasy", "https://player.videasy.net/movie/$tmdbId"),
            Embed("VidSrc", "https://vidsrc.me/embed/movie?tmdb=$tmdbId"),
            Embed("VidSrc.to", "https://vidsrc.to/embed/movie/$tmdbId"),
            Embed("MultiEmbed", "https://multiembed.mov/?video_id=$tmdbId&tmdb=1")
        ) else listOf(
            Embed("SmashyStream", "https://embed.smashystream.com/playere.php?tmdb=$tmdbId&season=$season&episode=$episode"),
            // v45: was ".../embedtv/$tmdbId&s=$season&e=$episode" (no '?')
            // - the '&' becomes part of the path, the server rejects it
            // (verified live: HTTP 000 with '&', HTTP 200 with '?').
            Embed("2Embed", "https://www.2embed.cc/embedtv/$tmdbId?s=$season&e=$episode"),
            Embed("VidLink", "https://vidlink.pro/tv/$tmdbId/$season/$episode"),
            Embed("Videasy", "https://player.videasy.net/tv/$tmdbId/$season/$episode"),
            Embed("VidSrc", "https://vidsrc.me/embed/tv?tmdb=$tmdbId&season=$season&episode=$episode"),
            Embed("VidSrc.to", "https://vidsrc.to/embed/tv/$tmdbId/$season/$episode"),
            Embed("MultiEmbed", "https://multiembed.mov/?video_id=$tmdbId&tmdb=1&s=$season&e=$episode")
        )
    }

    // ------------------------------------------------------------------
    // 2Embed (v45): Cloudstream has NO extractor for 2embed.cc, so
    // loadExtractor on the embed URL always returns false. But the
    // embed page itself is plain HTML carrying the real player in
    // <iframe id="iframesrc" data-src="..."> (verified live
    // 2026-11-28, movie 1726: streamsrcs.2embed.cc/swish?id=...
    // - a StreamWish URL, which Cloudstream DOES know via
    // unshortenLinkSafe + the StreamWish extractor; TV pages carry
    // a vidsrc.buzz embed instead). Returns the data-src, or null.
    // ------------------------------------------------------------------

    fun twoEmbedDataSrc(html: String): String? {
        return try {
            val doc = org.jsoup.Jsoup.parse(html)
            doc.selectFirst("iframe#iframesrc[data-src]")?.attr("data-src")?.trim()?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("iframe[data-src]")?.attr("data-src")?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Soft Arabic subtitles (v62). The TMDB-embed players give no burned-in
    // Arabic, so we look up Arabic .srt files by IMDb id on the keyless
    // Stremio OpenSubtitles endpoint.
    // ------------------------------------------------------------------

    /** IMDb id (tt1234567) found in the 2Embed page (its share-embed field), or null. */
    fun imdbIdFromEmbed(html: String): String? =
        Regex("""2embed\.cc/embed/(tt\d{6,10})""").find(html)?.groupValues?.get(1)

    /** Arabic subtitle file URLs from the OpenSubtitles-v3 JSON, at most [max]. */
    fun arabicSubtitleUrls(json: String, max: Int = 4): List<String> {
        val out = ArrayList<String>()
        val obj = Regex("""\{[^{}]*\}""")
        for (m in obj.findAll(json)) {
            val o = m.value
            if (!Regex(""""lang"\s*:\s*"ara"""").containsMatchIn(o)) continue
            val u = Regex(""""url"\s*:\s*"(https?:[^"]+)"""").find(o)?.groupValues?.get(1)?.replace("\\/", "/") ?: continue
            if (u !in out) out.add(u)
            if (out.size >= max) break
        }
        return out
    }

    // ------------------------------------------------------------------
    // Search matching: Arabic-aware normalisation (alef forms, teh
    // marbuta, tatweel, diacritics) so "آيرون" matches "ايرون مان".
    // ------------------------------------------------------------------

    fun normalize(s: String): String {
        var out = s.lowercase()
        out = out.replace(Regex("[ً-ٰٟـ]"), "")
        out = out.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ة', 'ه').replace('ى', 'ي')
        return out.replace(Regex("\\s+"), " ").trim()
    }

    fun matches(card: Card, query: String): Boolean {
        val q = normalize(query)
        if (q.isBlank()) return false
        if (normalize(card.title).contains(q)) return true
        val slugText = normalize(card.slug.replace('-', ' '))
        return slugText.contains(q)
    }

    // ------------------------------------------------------------------
    // TVMaze JSON (api.tvmaze.com, free, no key). Parsed with regex on
    // purpose: no JSON dependency, and the API shape is fixed.
    //   search: [{"score":..,"show":{"id":305,"name":"Black Mirror",..}}]
    //   episodes: [{"id":..,"name":"..","season":1,"number":1,..}, ...]
    // ------------------------------------------------------------------

    /** All (id, name) shows in a TVMaze /search/shows response, in
     * ranking order. The show object is {"id":..,"url":..,"name":..}
     * - id and name are NOT adjacent, so read them separately. */
    fun tvmazeShows(searchJson: String): List<Pair<Int, String>> {
        val shows = mutableListOf<Pair<Int, String>>()
        var from = 0
        while (true) {
            val at = searchJson.indexOf("\"show\"", from)
            if (at < 0) break
            val chunk = searchJson.substring(at, minOf(at + 400, searchJson.length))
            val id = Regex(""""id"\s*:\s*(\d+)""").find(chunk)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val name = Regex(""""name"\s*:\s*"((?:[^"\\]|\\.)*)""").find(chunk)?.groupValues?.getOrNull(1)
            if (id != null && name != null) shows.add(id to name)
            from = at + 6
        }
        return shows
    }

    /** First show id whose name normalises to the query (or the first
     * result when nothing matches exactly - TVMaze already ranks). */
    fun tvmazeShowId(searchJson: String, query: String): Int? {
        val shows = tvmazeShows(searchJson)
        if (shows.isEmpty()) return null
        val nq = normalize(query)
        shows.firstOrNull { normalize(it.second) == nq }?.let { return it.first }
        return shows.first().first
    }

    /** Episodes from /shows/{id}/episodes, in API order. Each object
     * starts with {"id": - split on that and read name/season/number
     * per object (a single regex over the whole object breaks on the
     * nested rating/image/_links objects inside it). */
    fun tvmazeEpisodes(episodesJson: String): List<EpisodeInfo> {
        val out = mutableListOf<EpisodeInfo>()
        val chunks = episodesJson.split(Regex("""\{"id"\s*:""")).drop(1)
        for (chunk in chunks) {
            val season = Regex(""""season"\s*:\s*(\d+)""").find(chunk)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: continue
            val number = Regex(""""number"\s*:\s*(\d+)""").find(chunk)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: continue
            val name = Regex(""""name"\s*:\s*"((?:[^"\\]|\\.)*)""").find(chunk)?.groupValues?.getOrNull(1)
                ?.replace("\\\"", "\"")
            out.add(EpisodeInfo(season, number, name?.takeIf { it.isNotBlank() }))
        }
        return out
    }

// ------------------------------------------------------------------
// 2vcdn (v46): رابط data-src في 2Embed ليس StreamWish. إنه صفحة
// "swish" هيكلية (streamsrcs.2embed.cc/swish?id=...): 1,299 بايت،
// فيها <iframe id="framesrc" src="<id>"> تحمل مجرّد id، وملف
// swish.js يعيد كتابتها وقت التشغيل إلى "https://2vcdn.skin/e/" + id.
// v45 كان يمرّر رابط swish إلى loadExtractor، الذي لا يملك مستخرجاً
// له (وقد يوجّهه لمستخرج خاطئ عبر المطابقة الغامضة). v46 يتبع
// السلسلة بنفسه. مثبت حياً 2026-11-28 (Iron Man 1726):
//   swish 200 (1,299 بايت، iframe src "wkkitxki0iya")
//   -> https://2vcdn.skin/e/wkkitxki0iya 200 (14,501 بايت، JWPlayer
//      + كتلة eval واحدة) -> فك التشفير -> links.hls4/hls3/hls2.
// ------------------------------------------------------------------

/** رابط المشغّل الحقيقي خلف صفحة swish: الـid في الـiframe يُعاد
 * كتابته تماماً كما يفعل swish.js في الصفحة نفسها
 * ("https://2vcdn.skin/e/" + id). يعيد null إذا لم توجد iframe
 * framesrc. وإذا كان src رابطاً كاملاً أصلاً يُعاد كما هو. */
fun swishPlayerUrl(swishHtml: String): String? {
    return try {
        val doc = org.jsoup.Jsoup.parse(swishHtml)
        val src = doc.selectFirst("iframe#framesrc")?.attr("src")?.trim()
            ?: doc.selectFirst("iframe[src]")?.attr("src")?.trim()
            ?: return null
        if (src.isBlank()) return null
        if (src.startsWith("http://") || src.startsWith("https://")) src
        else "https://2vcdn.skin/e/$src"
    } catch (_: Exception) {
        null
    }
}

/** روابط التشغيل من صفحة 2vcdn بعد فك تشفيرها، بالترتيب الذي
 * يستخدمه المشغّل نفسه (hls4 ثم hls3 ثم hls2 — فالإعداد يقرأ
 * links.hls4 || links.hls3 || links.hls2). hls4 رابط نسبي
 * /stream/.../master.m3u8 يُحلّ مقابل 2vcdn.skin. فارغة إذا لم
 * توجد روابط في الصفحة. يعيد أزواج (الاسم، الرابط). */
fun vcdnLinks(unpacked: String): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    for (key in listOf("hls4", "hls3", "hls2")) {
        val raw = Regex(""""$key"\s*:\s*"([^"]+)"""").find(unpacked)
            ?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (raw.isBlank()) continue
        val abs = when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.startsWith("/") -> "https://2vcdn.skin$raw"
            else -> continue
        }
        if (out.none { it.second == abs }) out.add(key to abs)
    }
    return out
}

// ------------------------------------------------------------------
// vidsrc.buzz (v46): التضمين المباشر للعنوان
// (https://vidsrc.buzz/embed/movie/<tmdbId> و
// /embed/tv/<tmdbId>/<s>/<e>) صفحة مشغّل ~100KB تحمل كائن Q:
// Q = {"type":"movie","id":"tt0371746","s":0,"e":0,"t":"<token>",...}.
// ومصادرها من /pl/api.php?a=sources&type=..&id=..&s=..&e=..&t=..
// (وسم <base href="/pl/"> يجعل api.php النسبي يُحلّ هناك).
// مثبت حياً 2026-11-28: صفحة التضمين تجيب 200 ومعها التوكن؛
// أما استدعاء api.php فيجيب 403 {"error":"unavailable"} من جهاز
// التطوير هذا (محجوب) — فالاختبار على الهاتف هو الفيصل.
// ------------------------------------------------------------------

data class VidsrcQuery(val type: String, val id: String, val season: Int, val episode: Int, val token: String)

/** كائن Q في صفحة تضمين vidsrc.buzz، أو null. */
fun vidsrcQuery(embedHtml: String): VidsrcQuery? {
    return try {
        val m = Regex(
            """Q\s*=\s*\{"type"\s*:\s*"([^"]+)"\s*,\s*"id"\s*:\s*"([^"]+)"\s*,\s*"s"\s*:\s*(\d+)\s*,\s*"e"\s*:\s*(\d+)\s*,\s*"t"\s*:\s*"([^"]+)""""
        ).find(embedHtml) ?: return null
        val (type, id, s, e, token) = m.destructured
        if (type.isBlank() || id.isBlank() || token.isBlank()) return null
        VidsrcQuery(type, id, s.toIntOrNull() ?: 0, e.toIntOrNull() ?: 0, token)
    } catch (_: Exception) {
        null
    }
}

/** رابط API المصادر لصفحة تضمين vidsrc.buzz، أو null. */
fun vidsrcSourcesUrl(embedHtml: String): String? {
    val q = vidsrcQuery(embedHtml) ?: return null
    val enc = java.net.URLEncoder.encode(q.token, "UTF-8")
    return "https://vidsrc.buzz/pl/api.php?a=sources&type=${q.type}&id=${q.id}&s=${q.season}&e=${q.episode}&t=$enc"
}

/** روابط التشغيل من استجابة مصادر vidsrc.buzz. مخطط JSON الدقيق
 * لا يمكن التحقق منه من جهاز التطوير (الـAPI يجيب 403 هناك)،
 * لذلك يُبحث بطريقة لا تعتمد على المخطط عن أي رابط .m3u8/.mp4 —
 * نفس أسلوب MyCimaServers.okstreamMediaUrl. فارغة إذا لم تحمل
 * الاستجابة أي رابط وسائط. */
fun vidsrcMediaUrls(json: String): List<String> {
    return try {
        Regex("""https?://[^\s"\\]+\.(?:m3u8|mp4)(?:[?#][^\s"\\]*)?""")
            .findAll(json).map { it.value }.distinct().toList()
    } catch (_: Exception) {
        emptyList()
    }
}
}

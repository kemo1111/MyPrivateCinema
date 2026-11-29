package com.example

import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/**
 * Last-resort resolver for JS-only embed players (vidsrc, 2Embed, VidLink, Videasy, Smashy, MultiEmbed
 * and similar) that have no extractor in CloudStream. It loads the embed page in the app's own
 * WebView (CloudStream's WebViewResolver, which also passes Cloudflare challenges), watches the
 * requests the page makes, and returns the first real .m3u8/.mp4 request. Needs a device WebView, so
 * it cannot run in unit tests; the matching rules are tested instead.
 */
object WebEmbedResolver {
    /** Two WebViews at once is enough for the phone and keeps the home thread free. */
    private val gate = Semaphore(2)

    val MEDIA = Regex("""\.(m3u8|mp4)(\?|$)""", RegexOption.IGNORE_CASE)
    private val JUNK = Regex(
        """(doubleclick|googlesyndication|googletagmanager|adsterra|histats|popads|/ads?/|banner|thumb|sprite|preview|storyboard|\.vtt|\.jpg|\.png|\.webp)""",
        RegexOption.IGNORE_CASE
    )

    /** Neuters service workers and taps the play controls of tap-to-start players. */
    val START_SCRIPT = """
        (function(){
          try{ if(navigator.serviceWorker){ navigator.serviceWorker.register=function(){return Promise.reject(new Error('off'))}; } }catch(e){}
          var sel=['.jw-icon-display','.jw-display-icon-container','.vjs-big-play-button','.plyr__control--overlaid','.play-button','#play','button[aria-label*=lay]','video'];
          function tap(){ sel.forEach(function(q){ document.querySelectorAll(q).forEach(function(e){ try{ if(e.tagName==='VIDEO'){e.muted=true;e.play&&e.play();} else {e.click();} }catch(x){} }); }); }
          tap(); setTimeout(tap,1500); setTimeout(tap,4000); setTimeout(tap,8000);
        })();
    """.trimIndent()

    fun isMedia(url: String): Boolean = MEDIA.containsMatchIn(url) && !JUNK.containsMatchIn(url)

    /** Hosts that only exist as JS players: the ones worth a WebView attempt. */
    private val JS_HOSTS = listOf(
        "vidsrc", "vid-src", "2embed", "vidlink", "videasy", "smashystream", "multiembed",
        "embedwave", "autoembed", "vidspark", "embed-api", "vidrift", "nxsha", "vsembed"
    )

    fun isJsEmbedHost(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        return JS_HOSTS.any { host.contains(it) }
    }

    suspend fun sniff(
        source: String,
        label: String,
        embedUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        timeoutMs: Long = 30_000L
    ): Boolean {
        val found = withTimeoutOrNull(timeoutMs) {
            gate.withPermit {
                runCatching {
                    val resolver = WebViewResolver(
                        interceptUrl = MEDIA,
                        additionalUrls = emptyList(),
                        script = START_SCRIPT,
                        timeout = timeoutMs - 3_000L
                    )
                    val req: Request = com.lagradost.nicehttp.requestCreator(
                        "GET", embedUrl, headers = mapOf("Referer" to referer)
                    )
                    val (first, more) = resolver.resolveUsingWebView(req) { r -> isMedia(r.url.toString()) }
                    (listOfNotNull(first) + more).firstOrNull { isMedia(it.url.toString()) }
                }.getOrNull()
            }
        } ?: return false
        val url = found.url.toString()
        val probeHeaders = found.headers.toMap().filterKeys { it.equals("Referer", true) || it.equals("Origin", true) || it.equals("User-Agent", true) }
            .let { if (it.keys.none { k -> k.equals("Referer", true) }) it + ("Referer" to embedUrl) else it }
        if (!HlsProbe.passes(url, probeHeaders)) {
            println("WebEmbedResolver: probe failed for $label ${java.net.URI(url).host}")
            return false
        }
        val type = if (url.contains(".m3u8", ignoreCase = true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        val hdrs = found.headers.toMap().filterKeys { it.equals("Referer", true) || it.equals("Origin", true) || it.equals("User-Agent", true) }
        callback(newExtractorLink(source, label, url, type) {
            this.referer = embedUrl
            this.quality = Qualities.Unknown.value
            this.headers = hdrs
        })
        return true
    }
}

package com.example

import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

    private const val JUNK_PATTERN =
        """(doubleclick|googlesyndication|googletagmanager|adsterra|histats|popads|/ads?/|banner|thumb|sprite|preview|storyboard|\.vtt|\.jpg|\.png|\.webp)"""

    val MEDIA = Regex("""\.(m3u8|mp4|mpd)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val M3U8_RE = Regex("""\.m3u8(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val MPD_RE = Regex("""\.mpd(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val JUNK = Regex(JUNK_PATTERN, RegexOption.IGNORE_CASE)

    /** Junk is judged on the URL path only: a token or "?preview=0" in the query must not reject a real stream. */
    private fun isJunk(url: String): Boolean = JUNK.containsMatchIn(url.substringBefore('?').substringBefore('#'))

    /** Link type from the URL path, not from a substring anywhere in the query. */
    fun mediaKind(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        return when {
            M3U8_RE.containsMatchIn(path) -> "m3u8"
            MPD_RE.containsMatchIn(path) -> "mpd"
            else -> "video"
        }
    }

    private fun mediaType(url: String): ExtractorLinkType = when (mediaKind(url)) {
        "m3u8" -> ExtractorLinkType.M3U8
        "mpd" -> ExtractorLinkType.DASH
        else -> ExtractorLinkType.VIDEO
    }

    /** Neuters service workers and taps the play controls of tap-to-start players. */
    val START_SCRIPT = """
        (function(){
          try{ if(navigator.serviceWorker){ navigator.serviceWorker.register=function(){return Promise.reject(new Error('off'))}; } }catch(e){}
          var sel=['.jw-icon-display','.jw-display-icon-container','.vjs-big-play-button','.plyr__control--overlaid','.play-button','#play','button[aria-label*="play" i]','video'];
          function tap(){ var v0=document.querySelector('video'); if(v0&&!v0.paused&&v0.currentTime>0) return; sel.forEach(function(q){ document.querySelectorAll(q).forEach(function(e){ try{ if(e.tagName==='VIDEO'){e.muted=true;var pp=e.play&&e.play();if(pp&&pp.catch)pp.catch(function(){});} else {e.click();} }catch(x){} }); }); }
          tap(); setTimeout(tap,1500); setTimeout(tap,4000); setTimeout(tap,8000);
        })();
    """.trimIndent()

    /**
     * JS fetch/XHR bridge. CloudStream's WebViewResolver has no JavascriptInterface and no
     * onPageStarted hook, so the page script reports media URLs the only way the resolver can
     * observe: it fires a request to a marker URL that shouldInterceptRequest sees, with the real
     * URL in the query. Players that fetch playlists from JS (blob/MSE) become visible this way.
     * The script runs at page load, so requests made before it are not seen.
     */
    const val BRIDGE_MARKER = "https://cs-bridge.invalid/b?u="
    val INTERCEPT = Regex(
        """^(?![^?#]*$JUNK_PATTERN).*(\.(m3u8|mp4|mpd)(\?|#|$)|cs-bridge\.invalid/b\?u=)""",
        RegexOption.IGNORE_CASE
    )
    private val BRIDGE_MEDIA = Regex("""\.(m3u8|mp4|mpd)(\?|#|$)""", RegexOption.IGNORE_CASE)

    /** Pure matcher: does this URL (from a fetch/XHR call) look like a real playlist or video file? */
    fun isBridgeMedia(url: String): Boolean =
        url.startsWith("http", ignoreCase = true) && BRIDGE_MEDIA.containsMatchIn(url) && !isJunk(url)

    /** Real URL carried by a bridge marker request, or null if this is not a marker or carries junk. */
    fun unwrapBridge(url: String): String? {
        val i = url.indexOf(BRIDGE_MARKER, ignoreCase = true)
        if (i < 0) return null
        val raw = url.substring(i + BRIDGE_MARKER.length).substringBefore('&')
        val dec = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        return dec.takeIf { isBridgeMedia(it) }
    }

    val BRIDGE_SCRIPT = """
        (function(){
          if(window.__csBridge) return; window.__csBridge=true;
          var seen={}; var re=/\.(m3u8|mp4|mpd)(\?|#|${'$'})/i;
          function rep(u){ try{
            if(!u) return; u=String(u.url||u);
            u=new URL(u, document.baseURI).href;
            if(!re.test(u)||seen[u]) return; seen[u]=1;
            var m='${BRIDGE_MARKER}'+encodeURIComponent(u);
            var i=new Image(); i.src=m;
            try{ if(of) of.call(window,m,{mode:'no-cors'}).catch(function(){}); }catch(x){}
          }catch(e){} }
          try{ var of=window.fetch; window.fetch=function(a,b){ rep(a); return of.apply(this,arguments); }; }catch(e){}
          try{ var oo=XMLHttpRequest.prototype.open; XMLHttpRequest.prototype.open=function(m,u){ rep(u); return oo.apply(this,arguments); }; }catch(e){}
        })();
    """.trimIndent()

    fun isMedia(url: String): Boolean = MEDIA.containsMatchIn(url) && !isJunk(url)

    /** Hosts that only exist as JS players: the ones worth a WebView attempt. */
    private val JS_HOSTS = listOf(
        "vidsrc", "vid-src", "2embed", "vidlink", "videasy", "smashystream", "multiembed",
        "okstream", "fastvip", "embedwave", "autoembed", "vidspark", "embed-api", "vidrift", "nxsha", "vsembed"
    )

    fun isJsEmbedHost(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        return JS_HOSTS.any { host.contains(it) }
    }

    private fun originOf(url: String): String? {
        val u = url.toHttpUrlOrNull() ?: return null
        val defPort = (u.scheme == "http" && u.port == 80) || (u.scheme == "https" && u.port == 443)
        return "${u.scheme}://${u.host}" + if (defPort) "" else ":${u.port}"
    }

    /**
     * Headers used for BOTH the probe and the player, so they cannot disagree. Keys are normalised.
     * Referer: what the WebView sent; else the embed page, but only when the caller had a referer
     * (okstream rejects any Referer, so a blank-referer call stays Referer-less). Origin: the
     * bridge reports through an image request, which carries no Origin, so it is rebuilt from the
     * embed page for cross-origin media.
     */
    fun buildMediaHeaders(
        raw: Map<String, String>,
        mediaUrl: String,
        embedUrl: String,
        callerReferer: String,
        bridged: Boolean,
        cookie: String? = null
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((k, v) in raw) when {
            k.equals("Referer", true) -> out["Referer"] = v
            k.equals("Origin", true) -> out["Origin"] = v
            k.equals("User-Agent", true) -> out["User-Agent"] = v
            k.equals("Cookie", true) -> out["Cookie"] = v
        }
        if ("Referer" !in out && callerReferer.isNotBlank()) out["Referer"] = embedUrl
        if (bridged && "Origin" !in out && "Referer" in out) {
            val eo = originOf(embedUrl)
            val mo = originOf(mediaUrl)
            if (eo != null && mo != null && !eo.equals(mo, ignoreCase = true)) out["Origin"] = eo
        }
        if ("Cookie" !in out && !cookie.isNullOrBlank()) out["Cookie"] = cookie
        return out
    }

    private fun cookieFor(url: String): String? =
        runCatching { android.webkit.CookieManager.getInstance()?.getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }

    suspend fun sniff(
        source: String,
        label: String,
        embedUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        timeoutMs: Long = 30_000L
    ): Boolean {
        // The timeout covers the wait for a free WebView slot too, so the WebView gets what is left.
        val deadline = System.currentTimeMillis() + timeoutMs
        val candidates = withTimeoutOrNull(timeoutMs) {
            gate.withPermit {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 4_000L) return@withPermit emptyList()
                try {
                    val resolver = WebViewResolver(
                        interceptUrl = INTERCEPT,
                        additionalUrls = emptyList(),
                        script = BRIDGE_SCRIPT + "\n" + START_SCRIPT,
                        timeout = (remaining - 3_000L).coerceAtLeast(1_000L)
                    )
                    val req: Request = com.lagradost.nicehttp.requestCreator(
                        "GET", embedUrl, headers = if (referer.isBlank()) emptyMap() else mapOf("Referer" to referer)
                    )
                    val (first, more) = resolver.resolveUsingWebView(req) { r -> r.url.toString().let { u -> isMedia(u) || unwrapBridge(u) != null } }
                    (listOfNotNull(first) + more).mapNotNull { c ->
                        val rawUrl = c.url.toString()
                        val bridged = unwrapBridge(rawUrl)
                        val media = bridged ?: rawUrl.takeIf { isMedia(it) } ?: return@mapNotNull null
                        Triple(media, c.headers.toMap(), bridged != null)
                    }.sortedBy { it.third } // direct requests (real headers) before bridged beacons
                        .distinctBy { it.first }
                        .sortedBy { (u, _, _) -> when (mediaKind(u)) { "m3u8" -> 0; "mpd" -> 1; else -> 2 } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }.orEmpty()
        for ((url, rawHeaders, bridged) in candidates) {
            val hdrs = buildMediaHeaders(rawHeaders, url, embedUrl, referer, bridged, cookieFor(url))
            if (!HlsProbe.passes(url, hdrs)) {
                val host = url.toHttpUrlOrNull()?.host.orEmpty()
                println("WebEmbedResolver: probe failed for $label $host")
                continue
            }
            callback(newExtractorLink(source, label, url, mediaType(url)) {
                this.referer = hdrs["Referer"].orEmpty()
                this.quality = Qualities.Unknown.value
                this.headers = hdrs - "Referer"
            })
            return true
        }
        return false
    }
}

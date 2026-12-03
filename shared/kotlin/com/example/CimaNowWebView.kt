package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * v3: WebView-driven watch resolver for Cima Now.
 *
 * Why this exists (all verified live 2026-12-03 from a real browser):
 *  - <detail>watching/ without a ?token= now serves the site's
 *    MARKETING landing page (HTTP 200, ~26 KB, nothing to decrypt).
 *    The token comes only from the freex shortlink flow (countdown
 *    page -> "مشاهدة وتحميل" button -> redirect to watching/?token=).
 *  - The wp-json fallback is dead: /wp-json/wp/v2/posts answers 403
 *    with the "ستوب! المخرج عايز كدة" block page for everyone.
 *  - core.php?action=switch now 403s unless the URL carries a
 *    signature (_chk FNV hash + st ticket) that the watch page's own
 *    scripts compute from a server-issued kx handshake; the kx
 *    endpoint itself 403s plain requests. Pure-HTTP playback is over.
 *  - The watch page is a new encryption (payload in a
 *    <script type="text/plain" data-...> attribute, xorshift
 *    bootstrap, server key share) that only the site's own
 *    JavaScript can unwrap.
 *
 * So the provider loads the watch flow in a small visible WebView,
 * lets the site's own scripts do their work, and harvests the embed
 * iframe URLs that appear (plus any .m3u8/.mp4 the player requests).
 * The countdown button is auto-clicked once per page; if the site
 * demands a real tap (Turnstile), the dialog is visible and the user
 * taps it. Server tabs respond only to trusted taps, so the user can
 * tap another server in the dialog to load it; every embed that
 * shows up is collected. Nothing is solved or bypassed
 * automatically beyond a plain button click.
 */
object CimaNowWebView {

    data class HarvestResult(
        val embeds: List<String>,
        val directMedia: List<String>,
        val finalUrl: String?
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    // DOM walk (no querySelector: the watch page hooks it to hide
    // iframes from scripts). Returns JSON {u, f[], clicked}.
    private const val HARVEST_JS =
        "(function(){" +
        "var btn=document.getElementById('downloadbtn');" +
        "var clicked=false;" +
        "if(btn&&!window.__cnAuto){window.__cnAuto=1;try{btn.click();clicked=true;}catch(e){}}" +
        "var out=[];" +
        "var walk=function(n,d){if(!n||d>30)return;if(n.nodeType!==1)return;" +
        "if(n.tagName==='IFRAME'){var s=n.getAttribute('src')||'';" +
        "if(s.indexOf('http')===0&&s.indexOf('cimanow.cc/wp-')===-1){out.push(s);}" +
        "try{if(n.contentDocument)walk(n.contentDocument.body,d+1);}catch(e){}}" +
        "var ch=n.children;for(var i=0;i<ch.length;i++){walk(ch[i],d+1);}};" +
        "try{walk(document.body,0);}catch(e){}" +
        "return JSON.stringify({u:location.href,f:out,c:clicked});})()"

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun harvest(
        activity: Activity,
        startUrl: String,
        siteLabel: String,
        timeoutMs: Long = 90_000L
    ): HarvestResult {
        if (activity.isFinishing || activity.isDestroyed) {
            return HarvestResult(emptyList(), emptyList(), null)
        }
        val res = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                harvestOnMain(activity, startUrl, siteLabel)
            }
        }
        return res ?: HarvestResult(emptyList(), emptyList(), null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun harvestOnMain(
        activity: Activity,
        startUrl: String,
        siteLabel: String
    ): HarvestResult = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        var dialogRef: Dialog? = null
        var webViewRef: WebView? = null
        var pollRunnable: Runnable? = null

        val embeds = LinkedHashSet<String>()
        val directs = LinkedHashSet<String>()
        // Only touched on the main thread (poller + JS callbacks), so plain vars are fine.
        var lastUrl: String? = null
        var firstEmbedAt = 0L
        var lastNewEmbedAt = 0L

        fun cleanupAndFinish() {
            if (!finished.compareAndSet(false, true)) return
            mainHandler.post {
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                pollRunnable = null
                runCatching { dialogRef?.dismiss() }
                webViewRef?.let { wv ->
                    runCatching { wv.stopLoading() }
                    runCatching { wv.loadUrl("about:blank") }
                    runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
                    runCatching { wv.removeAllViews() }
                    runCatching { wv.destroy() }
                }
                webViewRef = null
                dialogRef = null
            }
            if (cont.isActive) {
                cont.resume(
                    HarvestResult(
                        embeds.toList(),
                        directs.toList(),
                        lastUrl
                    )
                )
            }
        }

        cont.invokeOnCancellation { cleanupAndFinish() }

        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
        }
        dialogRef = dialog

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#16181D"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 16, 16)
            setBackgroundColor(Color.parseColor("#20232A"))
        }

        val titleView = TextView(activity).apply {
            text = "$siteLabel: اضغط زر المشاهدة ثم اختر سيرفر"
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val doneBtn = Button(activity).apply {
            text = "Done"
            setOnClickListener { cleanupAndFinish() }
        }

        header.addView(titleView)
        header.addView(doneBtn)

        val wv = WebView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mediaPlaybackRequiresUserGesture = false
        }
        webViewRef = wv

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(wv, true)
        }

        fun looksLikeEmbed(src: String): Boolean {
            if (!src.startsWith("http")) return false
            if (src.contains("cimanow.cc/wp-")) return false
            if (src.contains("googlesyndication") || src.contains("doubleclick")) return false
            return true
        }

        fun maybeFinish() {
            if (finished.get()) return
            // Done 10s after the last new embed once at least one was
            // seen (enough for the user to tap one more server tab);
            // the user can also close the dialog any time.
            if (firstEmbedAt > 0 && System.currentTimeMillis() - lastNewEmbedAt > 10_000L) {
                cleanupAndFinish()
            }
        }

        fun pollOnce(view: WebView) {
            if (finished.get()) return
            view.evaluateJavascript(HARVEST_JS) { raw ->
                if (finished.get()) return@evaluateJavascript
                try {
                    // raw is a JSON string literal containing our JSON object.
                    val unquoted = org.json.JSONArray("[$raw]").getString(0)
                    val obj = org.json.JSONObject(unquoted)
                    val u = obj.optString("u")
                    if (u.isNotBlank()) lastUrl = u
                    val arr = obj.optJSONArray("f")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val src = arr.optString(i).orEmpty()
                            if (looksLikeEmbed(src) && embeds.add(src)) {
                                val now = System.currentTimeMillis()
                                if (firstEmbedAt == 0L) firstEmbedAt = now
                                lastNewEmbedAt = now
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                maybeFinish()
            }
        }

        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme.orEmpty().lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                // Observe only: direct media the player fetches is a playable link.
                val u = request.url?.toString().orEmpty()
                val path = u.substringBefore('?').lowercase()
                if (path.endsWith(".m3u8") || path.endsWith(".mp4")) {
                    if (!u.contains("cimanow.cc/wp-")) directs.add(u)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView, loadedUrl: String?) {
                super.onPageFinished(view, loadedUrl)
                if (!loadedUrl.isNullOrBlank()) lastUrl = loadedUrl
                pollOnce(view)
            }
        }

        val poller = object : Runnable {
            override fun run() {
                if (finished.get()) return
                webViewRef?.let { pollOnce(it) }
                maybeFinish()
                mainHandler.postDelayed(this, 1_500L)
            }
        }
        pollRunnable = poller

        root.addView(header)
        root.addView(wv)
        dialog.setContentView(root)
        dialog.setOnCancelListener { cleanupAndFinish() }
        dialog.setOnDismissListener { cleanupAndFinish() }

        try {
            dialog.show()
            val dm = activity.resources.displayMetrics
            dialog.window?.setLayout(
                (dm.widthPixels * 0.94).toInt(),
                (dm.heightPixels * 0.78).toInt()
            )
            wv.loadUrl(startUrl)
            mainHandler.postDelayed(poller, 1_500L)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            cleanupAndFinish()
        }
    }
}

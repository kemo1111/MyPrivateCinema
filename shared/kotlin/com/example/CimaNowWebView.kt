package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * v5: real-browser handoff for Cima Now (rewritten from scratch).
 *
 * Why: freex2line.online (the countdown page that issues the watch token) sits
 * behind Cloudflare and rejects the embedded Android WebView, while the phone's
 * normal browser passes. So the check is never loaded inside the app:
 *
 *  1. [CimaNowBrowserHandoff.ask] opens the freex link in the phone's real browser
 *     and shows a small dialog. The user passes the page there, copies the final
 *     cimanow.cc/.../watching/?token=<64 hex> address, comes back and taps Paste.
 *  2. The pasted address is validated (cimanow host, /watching/ path, 64-hex token).
 *  3. [CimaNowWebView.harvest] loads only that watching page (it works without
 *     cookies) and collects the player iframe addresses and direct m3u8/mp4 hits.
 *
 * Nothing here solves, automates or disguises any Cloudflare challenge: no
 * user-agent or header changes, no injected script before the watch page, no auto-click.
 */
object CimaNowBrowserHandoff {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tokenRe = Regex("""(?i)^https?://([a-z0-9-]+\.)*cimanow[a-z0-9.-]*/.*watching/?\?(.*&)?token=[0-9a-f]{64}(&.*)?$""")

    /** Pulls a valid watching URL out of free text (the clipboard may hold extra words). */
    fun extractWatchingUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        for (part in text.trim().split(Regex("""\s+"""))) {
            val cleaned = part.trim('"', '\'', '<', '>', '(', ')')
            if (!cleaned.contains("token=")) continue
            if (tokenRe.matches(cleaned)) return cleaned
        }
        return null
    }

    /** Opens [startUrl] in the real browser, waits for the user to paste the final address. Null if cancelled. */
    suspend fun ask(activity: Activity, startUrl: String, siteLabel: String): String? {
        if (activity.isFinishing || activity.isDestroyed) return null
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<String?> { cont ->
                val done = AtomicBoolean(false)
                var dialogRef: AlertDialog? = null
                fun finish(v: String?) {
                    if (!done.compareAndSet(false, true)) return
                    runCatching { dialogRef?.dismiss() }
                    if (cont.isActive) cont.resume(v)
                }
                cont.invokeOnCancellation {
                    done.set(true)
                    mainHandler.post { runCatching { dialogRef?.dismiss() } }
                }
                try {
                    val dialog = AlertDialog.Builder(activity)
                        .setTitle("$siteLabel: خطوة التحقق")
                        .setMessage(
                            "1) اتفتح الموقع في متصفح الموبايل. اعدي التحقق هناك.\n" +
                                "2) لما توصل لصفحة المشاهدة، انسخ الرابط من شريط العنوان.\n" +
                                "3) ارجع هنا واضغط \"لصق\"."
                        )
                        .setCancelable(true)
                        .setPositiveButton("لصق", null)
                        .setNeutralButton("فتح المتصفح تاني", null)
                        .setNegativeButton("إلغاء") { _, _ -> finish(null) }
                        .create()
                    dialog.setOnCancelListener { finish(null) }
                    dialogRef = dialog
                    dialog.show()
                    // Buttons are re-wired after show() so a wrong paste keeps the dialog open.
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = runCatching { cm?.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() }.getOrNull()
                        val url = extractWatchingUrl(text)
                        if (url != null) finish(url)
                        else Toast.makeText(activity, "الرابط اللي منسوخ مش رابط مشاهدة صحيح (watching/?token=...)", Toast.LENGTH_LONG).show()
                    }
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { openInBrowser(activity, startUrl) }
                    openInBrowser(activity, startUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    finish(null)
                }
            }
        }
    }

    private fun openInBrowser(activity: Activity, url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

object CimaNowWebView {

    data class HarvestResult(
        val embeds: List<String>,
        val directMedia: List<String>,
        val finalUrl: String?
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    // Pure DOM walk (no querySelector: the watch page hooks it to hide iframes).
    // n.src is already absolute, so protocol-relative srcs come out as full URLs.
    private const val HARVEST_JS =
        "(function(){" +
        "var out=[];" +
        "var walk=function(n,d){if(!n||d>30)return;if(n.nodeType!==1)return;" +
        "if(n.tagName==='IFRAME'){var s=n.src||n.getAttribute('src')||'';" +
        "if(s.indexOf('//')===0){s=location.protocol+s;}" +
        "if(s.indexOf('http')===0){out.push(s);}" +
        "try{if(n.contentDocument)walk(n.contentDocument.body,d+1);}catch(e){}}" +
        "var ch=n.children;for(var i=0;i<ch.length;i++){walk(ch[i],d+1);}};" +
        "try{walk(document.body,0);}catch(e){}" +
        "return JSON.stringify({u:location.href,f:out});})()"

    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        return u.startsWith("about:") ||
            u.contains("cimanow.cc/wp-") ||
            u.contains("challenges.cloudflare.com") ||
            u.contains("/cdn-cgi/") ||
            u.contains("hcaptcha") ||
            u.contains("recaptcha") ||
            u.contains("googlesyndication") ||
            u.contains("googletagmanager") ||
            u.contains("doubleclick") ||
            u.contains("adsterra") ||
            u.contains("popads") ||
            u.contains("histats")
    }

    /** Loads the validated watching URL in a visible dialog and harvests playable sources. */
    suspend fun harvest(
        activity: Activity,
        watchingUrl: String,
        siteLabel: String,
        timeoutMs: Long = 90_000L
    ): HarvestResult {
        if (activity.isFinishing || activity.isDestroyed) return HarvestResult(emptyList(), emptyList(), null)
        val res = withTimeoutOrNull(timeoutMs + 2_000L) {
            withContext(Dispatchers.Main.immediate) {
                harvestOnMain(activity, watchingUrl, siteLabel, timeoutMs)
            }
        }
        return res ?: HarvestResult(emptyList(), emptyList(), null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun harvestOnMain(
        activity: Activity,
        watchingUrl: String,
        siteLabel: String,
        timeoutMs: Long
    ): HarvestResult = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        var dialogRef: Dialog? = null
        var webViewRef: WebView? = null
        var pollRunnable: Runnable? = null
        var timeoutRunnable: Runnable? = null

        val embeds = Collections.synchronizedSet(LinkedHashSet<String>())
        val directs = Collections.synchronizedSet(LinkedHashSet<String>())
        val lastUrlRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val firstHitAt = java.util.concurrent.atomic.AtomicLong(0L)
        val lastNewHitAt = java.util.concurrent.atomic.AtomicLong(0L)

        fun cleanupAndFinish() {
            if (!finished.compareAndSet(false, true)) return
            val finalEmbeds = synchronized(embeds) { embeds.toList() }
            val finalDirects = synchronized(directs) { directs.toList() }
            val fin = lastUrlRef.get()
            mainHandler.post {
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                pollRunnable = null
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                timeoutRunnable = null
                runCatching { CookieManager.getInstance().flush() }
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
            if (cont.isActive) cont.resume(HarvestResult(finalEmbeds, finalDirects, fin))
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
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 16, 16)
            setBackgroundColor(Color.parseColor("#20232A"))
        }
        val titleView = TextView(activity).apply {
            text = "$siteLabel: اختر سيرفر لو مفيش تشغيل تلقائي"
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
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.setSupportMultipleWindows(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        webViewRef = wv
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }

        fun recordHit() {
            val now = System.currentTimeMillis()
            firstHitAt.compareAndSet(0L, now)
            lastNewHitAt.set(now)
        }

        fun maybeFinish() {
            if (finished.get()) return
            if (firstHitAt.get() > 0L && System.currentTimeMillis() - lastNewHitAt.get() > 10_000L) cleanupAndFinish()
        }

        fun pollOnce(view: WebView) {
            if (finished.get()) return
            val cur = view.url
            if (!cur.isNullOrBlank()) lastUrlRef.set(cur)
            view.evaluateJavascript(HARVEST_JS) { raw ->
                if (finished.get() || raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
                try {
                    val obj = org.json.JSONObject(org.json.JSONArray("[$raw]").getString(0))
                    val u = obj.optString("u")
                    if (u.isNotBlank()) lastUrlRef.set(u)
                    val arr = obj.optJSONArray("f")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val src = arr.optString(i).orEmpty()
                            if (src.startsWith("http", ignoreCase = true) && !isJunk(src) && embeds.add(src)) recordHit()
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
                val scheme = request.url?.scheme.orEmpty().lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url?.toString().orEmpty()
                val path = u.substringBefore('?').lowercase()
                if ((path.endsWith(".m3u8") || path.endsWith(".mp4")) && !isJunk(u) && directs.add(u)) {
                    recordHit()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView, loadedUrl: String?) {
                super.onPageFinished(view, loadedUrl)
                if (!loadedUrl.isNullOrBlank()) lastUrlRef.set(loadedUrl)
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
        val onTimeout = Runnable { cleanupAndFinish() }
        timeoutRunnable = onTimeout

        root.addView(header)
        root.addView(wv)
        dialog.setContentView(root)
        dialog.setOnCancelListener { cleanupAndFinish() }
        dialog.setOnDismissListener { cleanupAndFinish() }

        try {
            dialog.show()
            val dm = activity.resources.displayMetrics
            dialog.window?.setLayout((dm.widthPixels * 0.94).toInt(), (dm.heightPixels * 0.78).toInt())
            wv.loadUrl(watchingUrl)
            mainHandler.postDelayed(poller, 1_500L)
            mainHandler.postDelayed(onTimeout, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            cleanupAndFinish()
        }
    }
}

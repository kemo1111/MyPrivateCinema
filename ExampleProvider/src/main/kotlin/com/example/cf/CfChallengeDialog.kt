package com.example.cf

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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

sealed class ChallengeResult {
    data class Solved(val cookieHeader: String, val userAgent: String) : ChallengeResult()
    object Cancelled : ChallengeResult()
    object TimedOut : ChallengeResult()
    data class Failed(val reason: String) : ChallengeResult()
}

/**
 * Small, visible WebView dialog for manual human Cloudflare verification.
 * Built programmatically (no R.layout XML) so it works inside dynamically loaded .cs3 plugins.
 * Does NOT auto-solve, click, or inject any bypass scripts.
 */
object CfChallengeDialog {
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun show(
        activity: Activity,
        url: String,
        siteLabel: String,
        humanTimeoutMs: Long = 120_000L
    ): ChallengeResult {
        if (activity.isFinishing || activity.isDestroyed) {
            return ChallengeResult.Failed("Activity unavailable")
        }
        val targetHost = url.toHttpUrlOrNull()?.host?.lowercase()
            ?: return ChallengeResult.Failed("Invalid URL")

        val res = withTimeoutOrNull(humanTimeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                showOnMain(activity, url, targetHost, siteLabel)
            }
        }
        return res ?: ChallengeResult.TimedOut
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun showOnMain(
        activity: Activity,
        url: String,
        targetHost: String,
        siteLabel: String
    ): ChallengeResult = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        var dialogRef: Dialog? = null
        var webViewRef: WebView? = null
        var pollRunnable: Runnable? = null

        fun cleanupAndFinish(result: ChallengeResult) {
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
            if (cont.isActive) cont.resume(result)
        }

        cont.invokeOnCancellation {
            cleanupAndFinish(ChallengeResult.Cancelled)
        }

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
            text = "Verify ($siteLabel)"
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = Button(activity).apply {
            text = "Close"
            setOnClickListener { cleanupAndFinish(ChallengeResult.Cancelled) }
        }

        header.addView(titleView)
        header.addView(closeBtn)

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
        }
        webViewRef = wv

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(wv, true)
        }
        // Purge stale cf_clearance for this host only so the user gets a fresh challenge.
        val origin = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}" } ?: url
        cm.setCookie(origin, "cf_clearance=; Max-Age=0; Path=/")
        cm.flush()

        fun checkIfSolved(view: WebView) {
            if (finished.get()) return
            val currentUrl = view.url.orEmpty()
            val currentHost = currentUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
            if (currentHost.isEmpty() || currentUrl.contains("challenges.cloudflare.com", true) || currentUrl.contains("/cdn-cgi/", true)) {
                return
            }
            // Match exact host or parent/child domain (e.g. www.site.com <-> site.com)
            val sameSite = currentHost == targetHost ||
                currentHost.endsWith(".$targetHost") ||
                targetHost.endsWith(".$currentHost")
            if (!sameSite) return

            val cookies = cm.getCookie(currentUrl).orEmpty()
            if (!cookies.contains("cf_clearance=")) return

            // Confirm the page DOM is no longer showing the interstitial.
            view.evaluateJavascript(
                "(function(){var t=(document.title||'').toLowerCase();" +
                    "var b=(document.body&&document.body.innerText||'').slice(0,1200).toLowerCase();" +
                    "return (t.indexOf('just a moment')===-1 && t.indexOf('attention required')===-1 && " +
                    "b.indexOf('verify you are human')===-1 && b.indexOf('checking your browser')===-1 && " +
                    "!document.querySelector('iframe[src*=\"challenges.cloudflare.com\"]'));})()"
            ) { raw ->
                if (finished.get()) return@evaluateJavascript
                if (raw == "true") {
                    cm.flush()
                    val finalCookies = cm.getCookie(currentUrl)
                        ?: cm.getCookie(url)
                        ?: cookies
                    val ua = view.settings.userAgentString.orEmpty()
                    cleanupAndFinish(ChallengeResult.Solved(finalCookies, ua))
                }
            }
        }

        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme.orEmpty().lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onPageFinished(view: WebView, loadedUrl: String?) {
                super.onPageFinished(view, loadedUrl)
                checkIfSolved(view)
            }
        }

        // Poll lightly every 1s in case SPA/Turnstile clears without a full navigation event.
        val poller = object : Runnable {
            override fun run() {
                if (finished.get()) return
                webViewRef?.let { checkIfSolved(it) }
                mainHandler.postDelayed(this, 1_000L)
            }
        }
        pollRunnable = poller

        root.addView(header)
        root.addView(wv)
        dialog.setContentView(root)
        dialog.setOnCancelListener { cleanupAndFinish(ChallengeResult.Cancelled) }
        dialog.setOnDismissListener { cleanupAndFinish(ChallengeResult.Cancelled) }

        try {
            dialog.show()
            val dm = activity.resources.displayMetrics
            dialog.window?.setLayout(
                (dm.widthPixels * 0.92).toInt(),
                (dm.heightPixels * 0.72).toInt()
            )
            wv.loadUrl(url)
            mainHandler.postDelayed(poller, 1_500L)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            cleanupAndFinish(ChallengeResult.Failed(t.message ?: "Dialog show failed"))
        }
    }
}

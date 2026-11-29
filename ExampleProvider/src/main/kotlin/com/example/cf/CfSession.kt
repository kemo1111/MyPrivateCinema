package com.example.cf

import android.app.Activity
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Per-provider, in-memory Cloudflare session holder.
 * Instantiate ONE CfSession per provider; never share across providers.
 * Cleared automatically when the app process restarts.
 */
class CfSession(
    private val siteKey: String,
    private val activityProvider: () -> Activity? = { CloudStreamActivityLocator.currentActivity() },
    private val dismissCooldownMs: Long = 60_000L
) {
    data class HttpResult(
        val code: Int,
        val finalUrl: String,
        val headers: Headers,
        val body: String
    )

    @Volatile
    var userAgent: String? = null
        private set

    // Host -> (cookieName -> OkHttp Cookie), isolated strictly to this CfSession instance.
    private val store = ConcurrentHashMap<String, ConcurrentHashMap<String, Cookie>>()
    private val challengeMutex = Mutex()

    @Volatile
    private var suppressDialogUntilMs: Long = 0L

    private val isolatedCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val bucket = store.getOrPut(url.host.lowercase()) { ConcurrentHashMap() }
            for (c in cookies) {
                if (c.expiresAt < System.currentTimeMillis()) {
                    bucket.remove(c.name)
                } else {
                    bucket[c.name] = c
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val matched = mutableListOf<Cookie>()
            for ((_, bucket) in store) {
                val it = bucket.values.iterator()
                while (it.hasNext()) {
                    val c = it.next()
                    if (c.expiresAt < now) {
                        it.remove()
                    } else if (c.matches(url)) {
                        matched += c
                    }
                }
            }
            return matched
        }
    }

    private val uaInterceptor = Interceptor { chain ->
        val ua = userAgent
        val req = if (!ua.isNullOrBlank()) {
            chain.request().newBuilder().header("User-Agent", ua).build()
        } else {
            chain.request()
        }
        chain.proceed(req)
    }

    /**
     * Forked from CloudStream's base OkHttpClient (inherits DNS/TLS/proxy) but uses
     * this provider's isolated CookieJar and captured WebView UA. No CloudflareKiller attached.
     */
    val client: OkHttpClient = app.baseClient.newBuilder()
        .cookieJar(isolatedCookieJar)
        .addInterceptor(uaInterceptor)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun hasClearance(url: String): Boolean {
        val httpUrl = url.toHttpUrlOrNull() ?: return false
        return isolatedCookieJar.loadForRequest(httpUrl).any { it.name == "cf_clearance" }
    }

    fun clearSession() {
        store.clear()
        userAgent = null
        suppressDialogUntilMs = 0L
    }

    private fun importCookieHeader(url: String, cookieHeader: String) {
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val bucket = store.getOrPut(httpUrl.host.lowercase()) { ConcurrentHashMap() }
        cookieHeader.split(";").forEach { rawPair ->
            val trimmed = rawPair.trim()
            if (trimmed.isEmpty()) return@forEach
            val parsed = Cookie.parse(httpUrl, trimmed)
                ?: trimmed.substringBefore('=', "").takeIf { it.isNotEmpty() }?.let { name ->
                    val value = trimmed.substringAfter('=', "")
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(httpUrl.host)
                        .path("/")
                        .build()
                }
            if (parsed != null) {
                bucket[parsed.name] = parsed
            }
        }
    }

    fun isChallenge(code: Int, headers: Headers, body: String): Boolean {
        if (headers["cf-mitigated"].equals("challenge", ignoreCase = true)) return true
        val sample = body.take(4_096).lowercase()
        val hasMarker = sample.contains("just a moment") ||
            sample.contains("verify you are human") ||
            sample.contains("checking your browser") ||
            sample.contains("cf-turnstile") ||
            sample.contains("challenges.cloudflare.com") ||
            sample.contains("_cf_chl_opt") ||
            sample.contains("attention required")
        return hasMarker && (code == 403 || code == 503 || code == 429 || code == 200)
    }

    /**
     * Cheap probe to avoid re-showing the dialog if cookies are already valid.
     * Uses HEAD first (tiny response); falls back to 1-byte Range GET if origin rejects HEAD (405).
     */
    suspend fun probeValid(url: String): Boolean {
        if (!hasClearance(url)) return false
        return try {
            val headReq = Request.Builder().url(url).head().build()
            val headCode = execute(headReq, timeoutSec = 5L) { resp ->
                if (resp.header("cf-mitigated").equals("challenge", ignoreCase = true)) -1 else resp.code
            }
            if (headCode in 200..399) return true
            if (headCode != 405) return false

            val getReq = Request.Builder().url(url).header("Range", "bytes=0-1024").get().build()
            execute(getReq, timeoutSec = 5L) { resp ->
                val snippet = resp.body?.string().orEmpty()
                resp.code in 200..399 && !isChallenge(resp.code, resp.headers, snippet)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Performs a GET via this provider's isolated client.
     * If a genuine Cloudflare challenge is returned, opens the manual dialog at most once
     * (serialized per provider via [challengeMutex]) and retries the request exactly ONCE.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutSec: Long = 15L,
        accept: ((HttpResult) -> Boolean)? = null,
        challengeUrl: String = url
    ): HttpResult? {
        val first = runGet(url, headers, timeoutSec) ?: return null
        val isBad: (HttpResult) -> Boolean = { r ->
            if (accept != null) !accept(r) else isChallenge(r.code, r.headers, r.body)
        }
        if (!isBad(first)) return first

        if (System.currentTimeMillis() < suppressDialogUntilMs) return null

        val solved = challengeMutex.withLock {
            // Double-check: another concurrent request for this same provider may have just solved it.
            if (accept == null && probeValid(url)) return@withLock true
            if (System.currentTimeMillis() < suppressDialogUntilMs) return@withLock false

            val activity = activityProvider() ?: return@withLock false
            when (val res = CfChallengeDialog.show(activity, challengeUrl, siteKey)) {
                is ChallengeResult.Solved -> {
                    userAgent = res.userAgent.ifBlank { userAgent }
                    importCookieHeader(challengeUrl, res.cookieHeader)
                    true
                }
                ChallengeResult.Cancelled,
                ChallengeResult.TimedOut,
                is ChallengeResult.Failed -> {
                    suppressDialogUntilMs = System.currentTimeMillis() + dismissCooldownMs
                    false
                }
            }
        }

        if (!solved) return null

        // Retry ONCE with captured cookies + UA. Never reopen the dialog in a loop if still challenged.
        val retry = runGet(url, headers, timeoutSec) ?: return null
        if (isBad(retry)) {
            suppressDialogUntilMs = System.currentTimeMillis() + dismissCooldownMs
            return null
        }
        return retry
    }

    private suspend fun runGet(
        url: String,
        headers: Map<String, String>,
        timeoutSec: Long
    ): HttpResult? = try {
        val req = Request.Builder()
            .url(url)
            .apply {
                headers.forEach { (k, v) ->
                    // Do not override captured WebView UA if session already has one.
                    if (!k.equals("User-Agent", ignoreCase = true) || userAgent.isNullOrBlank()) {
                        header(k, v)
                    }
                }
            }
            .get()
            .build()
        execute(req, timeoutSec) { resp ->
            HttpResult(
                code = resp.code,
                finalUrl = resp.request.url.toString(),
                headers = resp.headers,
                body = resp.body?.string().orEmpty()
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private suspend fun <T> execute(
        request: Request,
        timeoutSec: Long,
        mapper: (Response) -> T
    ): T {
        val timedClient = client.newBuilder()
            .callTimeout(timeoutSec, TimeUnit.SECONDS)
            .build()
        val call = timedClient.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use(mapper)
                        if (cont.isActive) cont.resume(value)
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            })
        }
    }
}

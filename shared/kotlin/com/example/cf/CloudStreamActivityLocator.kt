package com.example.cf

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks the host app's live Activity without requiring a manifest-declared plugin Activity.
 * Call [install] once from your @CloudstreamPlugin's load(context) entry point.
 */
object CloudStreamActivityLocator {
    private val installed = AtomicBoolean(false)
    @Volatile
    private var current: WeakReference<Activity>? = null

    fun install(context: Context) {
        if (context is Activity) {
            current = WeakReference(context)
        }
        val app = context.applicationContext as? Application ?: return
        if (!installed.compareAndSet(false, true)) return

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {
                current = WeakReference(a)
            }
            override fun onActivityStarted(a: Activity) {
                current = WeakReference(a)
            }
            override fun onActivityResumed(a: Activity) {
                current = WeakReference(a)
            }
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {
                if (current?.get() === a) current = null
            }
        })
    }

    fun currentActivity(): Activity? {
        current?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { return it }
        // GUESS: fallback reflection for CloudStream 3 builds exposing CommonActivity.activity
        return reflectCommonActivity()?.takeIf { !it.isFinishing && !it.isDestroyed }
    }

    private fun reflectCommonActivity(): Activity? {
        return try {
            val clazz = Class.forName("com.lagradost.cloudstream3.CommonActivity")
            val field = clazz.getDeclaredField("activity").apply { isAccessible = true }
            val value = field.get(null)
            when (value) {
                is Activity -> value
                is WeakReference<*> -> value.get() as? Activity
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }
}

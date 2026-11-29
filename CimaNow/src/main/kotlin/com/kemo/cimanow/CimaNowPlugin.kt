package com.kemo.cimanow

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CimaNowPlugin : Plugin() {
    override fun load(context: Context) {
        com.example.cf.CloudStreamActivityLocator.install(context)
        registerMainAPI(com.example.CimaNowProvider())
    }
}

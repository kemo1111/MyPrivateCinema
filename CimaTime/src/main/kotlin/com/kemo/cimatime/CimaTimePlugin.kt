package com.kemo.cimatime

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CimaTimePlugin : Plugin() {
    override fun load(context: Context) {
        com.example.CrossServerSettings.appContext = context.applicationContext
        registerMainAPI(com.example.CimaTimeProvider())
    }
}

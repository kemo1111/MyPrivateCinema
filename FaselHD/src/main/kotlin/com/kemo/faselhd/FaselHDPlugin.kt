package com.kemo.faselhd

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FaselHDPlugin : Plugin() {
    override fun load(context: Context) {
        com.example.CrossServerSettings.appContext = context.applicationContext
        com.example.cf.CloudStreamActivityLocator.install(context)
        registerMainAPI(com.example.FaselHDProvider())
    }
}

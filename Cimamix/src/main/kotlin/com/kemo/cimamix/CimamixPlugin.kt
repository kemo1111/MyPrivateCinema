package com.kemo.cimamix

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CimamixPlugin : Plugin() {
    override fun load(context: Context) {
        com.example.CrossServerSettings.appContext = context.applicationContext
        registerMainAPI(com.example.CimamixProvider())
        registerExtractorAPI(com.example.CimamixAnafast())
        registerExtractorAPI(com.example.CimamixVidoba())
        registerExtractorAPI(com.example.CimamixVidspeed())
        registerExtractorAPI(com.example.CimamixUqload())
    }
}

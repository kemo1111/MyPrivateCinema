package com.kemo.akwam

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AkwamPlugin : Plugin() {
    override fun load(context: Context) {
        com.example.CrossServerSettings.appContext = context.applicationContext
        registerMainAPI(com.example.AkwamProvider())
        registerExtractorAPI(com.example.StreamRuby())
        registerExtractorAPI(com.example.StmRuby())
        registerExtractorAPI(com.example.RubyStream())
    }
}

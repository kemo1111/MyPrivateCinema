package com.kemo.getcima

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class GetCimaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(com.example.GetCimaProvider())
        registerExtractorAPI(com.example.GetCimaMixdrop())
        registerExtractorAPI(com.example.GetCimaMinochinos())
    }
}

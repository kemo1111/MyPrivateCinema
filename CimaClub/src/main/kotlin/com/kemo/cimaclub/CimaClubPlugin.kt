package com.kemo.cimaclub

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CimaClubPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(com.example.CimaClubProvider())
        registerExtractorAPI(com.example.VidSrcTo())
        registerExtractorAPI(com.example.VidSrcMe())
        registerExtractorAPI(com.example.VidSrcBuzz())
        registerExtractorAPI(com.example.MultiEmbed())
        registerExtractorAPI(com.example.TwoEmbedExtractor())
        registerExtractorAPI(com.example.VidLinkExtractor())
        registerExtractorAPI(com.example.VideasyExtractor())
        registerExtractorAPI(com.example.SmashyStreamExtractor())
    }
}

package com.kemo.fivetv

import android.content.Context
import com.example.FiveTvProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/** The standalone provider has its own name so it never clashes with the combined plugin's "5TV Kemo". */
class FiveTvStandaloneProvider : FiveTvProvider() {
    override var name = "5TV"
}

@CloudstreamPlugin
class FiveTvPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FiveTvStandaloneProvider())
    }
}

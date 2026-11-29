// Standalone plugin (per-site split). Shared sources are copied in from ExampleProvider at build time
// (each .cs3 is its own classloader, so shared code is compiled into every plugin).
version = 1

val sharedSrc = layout.buildDirectory.dir("shared-src")
val syncShared = tasks.register<Sync>("syncSharedSources") {
    filteringCharset = "UTF-8"
    from("../ExampleProvider/src/main/kotlin/com/example") {
        include("MyCimaProvider.kt", "MyCimaParser.kt", "MyCimaDomains.kt", "MyCimaGenres.kt", "ListingLoader.kt", "CimaClubParser.kt", "VidSrcExtractors.kt", "MultiEmbedExtractor.kt", "EmbedExtractors.kt", "HlsProbe.kt", "WebEmbedResolver.kt", "PackedJs.kt", "MyCimaServers.kt")
        filter { line -> line.replace("override var name = \"MyCima Kemo\"", "override var name = \"MyCima\"") }
    }
    into(sharedSrc.map { it.dir("com/example") })
}

cloudstream {
    description = "MyCima - مستقل"
    authors = listOf("Kemo")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    language = "ar"
    iconUrl = "https://upload.wikimedia.org/wikipedia/commons/2/2f/Korduene_Logo.png"
}

android {
    namespace = "com.kemo.mycima"
    sourceSets["main"].java.srcDir(sharedSrc)
}

tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") || it.name.startsWith("ksp") }.configureEach {
    dependsOn(syncShared)
}

dependencies {
    // The CloudStream app bundles coroutines at runtime; compile against it only.
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}

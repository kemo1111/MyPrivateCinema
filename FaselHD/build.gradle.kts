// Standalone plugin (per-site split). Shared sources are copied in from ExampleProvider at build time
// (each .cs3 is its own classloader, so shared code is compiled into every plugin).
version = 1

val sharedSrc = layout.buildDirectory.dir("shared-src")
val syncShared = tasks.register<Sync>("syncSharedSources") {
    filteringCharset = "UTF-8"
    from("../ExampleProvider/src/main/kotlin/com/example") {
        include("FaselHDProvider.kt", "CrossServers.kt", "cf/CfChallengeDialog.kt", "cf/CfSession.kt", "cf/CloudStreamActivityLocator.kt")
        filter { line -> line.replace("override var name = \"FaselHD Kemo\"", "override var name = \"FaselHD\"") }
    }
    into(sharedSrc.map { it.dir("com/example") })
}

cloudstream {
    description = "FaselHD - مستقل"
    authors = listOf("Kemo")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    language = "ar"
    iconUrl = "https://upload.wikimedia.org/wikipedia/commons/2/2f/Korduene_Logo.png"
}

android {
    namespace = "com.kemo.faselhd"
    sourceSets["main"].java.srcDir(sharedSrc)
}

tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") || it.name.startsWith("ksp") }.configureEach {
    dependsOn(syncShared)
}

dependencies {
    // The CloudStream app bundles coroutines at runtime; compile against it only.
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}

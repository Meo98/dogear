plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    applicationName = "liber-server"
    mainClass.set("app.liber.server.MainKt")
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.logback.classic)
    implementation(libs.twelvemonkeys.webp)
    // CMYK-/Adobe-JPEGs, an denen ImageIO sonst scheitert (Cover, Comicseiten).
    implementation(libs.twelvemonkeys.jpeg)
    // PDF-Metadaten und Titelseite für die eigene Bibliothek.
    implementation(libs.pdfbox)
    implementation(libs.sqlite.jdbc)
    // Entschärfen von XHTML/HTML/SVG aus EPUBs im Pub-Proxy.
    implementation(libs.jsoup)
    // Passwörter eigener Konten: bcrypt (aus ABS übernommen) prüfen, Argon2id hashen.
    implementation(libs.password4j)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Projektversion als Ressource, damit /api/status sie meldet (statt einer fest eingetragenen Zahl).
val projektVersion = project.version.toString()
val versionsRessource = tasks.register("versionsRessource") {
    val ziel = layout.buildDirectory.dir("generated/version")
    inputs.property("version", projektVersion)
    outputs.dir(ziel)
    doLast {
        val datei = ziel.get().file("app/liber/server/version.txt").asFile
        datei.parentFile.mkdirs()
        datei.writeText(projektVersion)
    }
}
sourceSets.main { resources.srcDir(versionsRessource) }

tasks.test {
    systemProperty("liber.projektVersion", projektVersion)
    // Vertrag mit dem Web: VertragTest vergleicht die DTO-Beispiele mit web/test/vertrag/*.json.
    // `-Pvertrag.schreiben` schreibt die Dateien neu.
    val vertragOrdner = rootProject.layout.projectDirectory.dir("web/test/vertrag")
    systemProperty("liber.vertragOrdner", vertragOrdner.asFile.absolutePath)
    val vertragSchreiben = project.hasProperty("vertrag.schreiben")
    systemProperty("liber.vertragSchreiben", vertragSchreiben.toString())
    inputs.property("vertragSchreiben", vertragSchreiben)
    inputs.files(fileTree(vertragOrdner)).withPropertyName("vertrag")
    // Echtes `readium` für die Live-Tests im ReadiumDienstTest; ohne READIUM werden sie übersprungen.
    val readium = System.getenv("READIUM")?.takeIf { it.isNotBlank() }
    if (readium != null) systemProperty("liber.readium", readium)
    inputs.property("readium", readium ?: "")
    // ffprobe/ffmpeg und der strenge Modus (fehlendes Werkzeug = rot) ändern das Ergebnis.
    for (name in listOf("FFPROBE", "FFMPEG", "LIBER_TESTS_STRENG")) {
        inputs.property(name, System.getenv(name) ?: "")
    }
}

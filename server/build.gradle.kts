plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    applicationName = "dogear-server"
    mainClass.set("app.dogear.server.MainKt")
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
    implementation(libs.sqlite.jdbc)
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
        val datei = ziel.get().file("app/dogear/server/version.txt").asFile
        datei.parentFile.mkdirs()
        datei.writeText(projektVersion)
    }
}
sourceSets.main { resources.srcDir(versionsRessource) }

tasks.test {
    systemProperty("dogear.projektVersion", projektVersion)
}

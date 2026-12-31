import java.time.Duration

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release-Signatur aus keystore.properties (lokal, nicht im Repo) oder aus
// Umgebungsvariablen (CI). Fehlt beides, bleibt der Release-Build unsigniert.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signierWert(propKey: String, envKey: String): String? =
    keystoreProps.getProperty(propKey) ?: System.getenv(envKey)

val signierDatei = signierWert("storeFile", "KEYSTORE_FILE")
val signierPasswort = signierWert("storePassword", "KEYSTORE_PASSWORD")
val signierAlias = signierWert("keyAlias", "KEY_ALIAS")
val signierSchluesselPasswort = signierWert("keyPassword", "KEY_PASSWORD")
val hatReleaseSignatur = listOf(signierDatei, signierPasswort, signierAlias, signierSchluesselPasswort)
    .all { !it.isNullOrBlank() }

android {
    namespace = "app.liber.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.liber"
        minSdk = 28
        targetSdk = 35
        versionCode = 12
        versionName = "0.11.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Vorgabe-Server der Anmeldemaske; kommt aus ~/.gradle/gradle.properties, nicht aus dem Repo.
        // «dogear.server» ist der alte Name (bis 0.6.0) und gilt weiter, wenn «liber.server» fehlt.
        val standardServer = providers.gradleProperty("liber.server")
            .orElse(providers.gradleProperty("dogear.server")).getOrElse("")
        buildConfigField("String", "STANDARD_SERVER", "\"$standardServer\"")
    }

    signingConfigs {
        if (hatReleaseSignatur) {
            create("release") {
                // Ein relativer storeFile-Pfad gilt ab app/, nicht ab dem Repo-Wurzelordner.
                storeFile = file(signierDatei!!)
                storePassword = signierPasswort
                keyAlias = signierAlias
                keyPassword = signierSchluesselPasswort
            }
        }
    }

    buildTypes {
        // Debug läuft neben der installierten Release-App (eigene ID, eigene Sitzung);
        // der Name «Liber Debug» kommt aus src/debug/res.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            if (hatReleaseSignatur) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    // Lint-Vital stürzt mit AGP 8.7.3 + Kotlin 2.1 ab (IncompatibleClassChangeError im
    // Lifecycle-Detektor); der Release-Build soll deswegen nicht scheitern.
    // Wieder einschalten nach AGP-Update (≥ 8.8) / Kotlin-Update.
    lint {
        checkReleaseBuilds = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Kein verschlüsselter Google-Abhängigkeitsblock in der APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Readium setzt java.time u. a. auch unter API 26 voraus.
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

// Room-Schema wird eingecheckt (app/schemas), damit spätere Migrationen geprüft werden können.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Ein hängender Test (z. B. verklemmte DB) bricht nach 15 Minuten ab, statt den Lauf endlos zu blockieren.
tasks.withType<Test>().configureEach {
    timeout.set(Duration.ofMinutes(15))
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.telephoto.zoomable.coil3)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.readium.adapter.pdfium)
    implementation(libs.androidx.fragment.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso)
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

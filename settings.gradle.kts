pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Nur für den Pdfium-Unterbau des Readium-PDF-Lesers; alles andere kommt nie von JitPack.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.marain87") }
        }
    }
}

rootProject.name = "dogear"

include(":shared")
include(":server")

// Die App braucht das Android-SDK; der Nix-Bau des Servers sieht kein app/-Verzeichnis.
if (file("app").isDirectory) include(":app")

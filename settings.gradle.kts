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
        exclusiveContent {
            forRepository { maven { url = uri(rootDir.resolve("third-party/glasmio-maven")) } }
            filter { includeGroup("io.github.neoruaa.glasmio") }
        }
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.topjohnwu.libsu")
                includeGroup("com.github.MuntashirAkon")
                includeGroup("com.github.MuntashirAkon.spake2-java")
            }
        }
    }
}
rootProject.name = "MoPulse"
include(":app")

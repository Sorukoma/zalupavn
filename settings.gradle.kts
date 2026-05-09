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
        // 🔥 Репозиторий для tun2socks (JitPack)
        maven { url = uri("https://jitpack.io") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        flatDir { dirs("libs") }
        // 🔥 Репозиторий для tun2socks (JitPack)
        maven { url = uri("https://jitpack.io") }
    }

}

rootProject.name = "zalupavn"
include(":app")
include(":lib")

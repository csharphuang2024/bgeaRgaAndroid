pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // requery/sqlite-android：支持 load_extension() 的 Android SQLite 发行版，
        // 用于加载 sqlite-vec 的 vec0 动态扩展（系统自带 SQLite 不允许加载扩展）。
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.requery") }
        }
    }
}
rootProject.name = "bgeaRgaAndroid"
include(":app")

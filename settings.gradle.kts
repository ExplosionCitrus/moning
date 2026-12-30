pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // Xposed API 只在这里发布（de.robv.android.xposed:api）
        maven("https://api.xposed.info/")
    }
}
rootProject.name = "moning"
include(":app")

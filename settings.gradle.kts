rootProject.name = "olliefms-cab"

pluginManagement {
    repositories {
        google()
        maven("https://repo1.maven.org/maven2")
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        maven("https://repo1.maven.org/maven2")
    }
}

check(file(".sdk/kotlin").isDirectory) { "Run scripts/get-sdk.sh first: it fetches the OllieFMS Kotlin SDK" }
includeBuild(".sdk/kotlin")

include(":core", ":app", ":manager")

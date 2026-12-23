plugins {
    id("com.android.application")
}

// Stands in for a company's device manager in scripts/test-managed.sh. Never shipped.
android {
    namespace = "org.olliefms.cab.manager"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "org.olliefms.cab.manager"
        minSdk = 29
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

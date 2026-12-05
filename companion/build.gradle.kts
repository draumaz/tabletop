plugins {
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "xyz.draumaz.tabletop"
    compileSdk = 36

    defaultConfig {
        applicationId = "xyz.draumaz.tabletop"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // Installed over adb, never through a store: the debug key is enough.
            signingConfig = signingConfigs["debug"]
        }
    }
}

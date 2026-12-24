import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing key lives in /keystore (gitignored). Without it, release builds come out
// unsigned instead of failing, so a fresh checkout still builds. See README "Sharing".
val releaseKeyProps = rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "com.voicetyping"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.voicetyping"
        // Android 12+. Originally for the system's wallpaper-based accent (to match
        // HeliBoard); since 1.3.0 the app has its own palette, but 12 stays the floor.
        minSdk = 31
        targetSdk = 36
        versionCode = 8
        versionName = "1.3.0"
    }

    signingConfigs {
        if (releaseKeyProps != null) {
            create("release") {
                storeFile = rootProject.file("keystore/" + releaseKeyProps.getProperty("storeFile"))
                storePassword = releaseKeyProps.getProperty("storePassword")
                keyAlias = releaseKeyProps.getProperty("keyAlias")
                keyPassword = releaseKeyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (releaseKeyProps != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// No runtime dependencies on purpose: the app uses only the Android platform, which keeps
// it small and easy to audit. Tests need a real org.json because the Android one is a stub.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

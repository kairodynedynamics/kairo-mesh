plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kairodyne.mesh.sdk"
    compileSdk = 36
    defaultConfig {
        minSdk = 29 // Android 10: foreground service types; X25519 is our own where the system has none (core/X25519.kt)
        consumerProguardFiles("tuketici.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        // on a Turkish computer Robolectric looks for its "Windows" library as "wındows"
        all { it.jvmArgs("-Duser.language=en", "-Duser.country=US") }
    }
}

kotlin { explicitApi() } // everything a host can see is chosen, never leaked by accident

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // Android's org.json is a stub in local unit tests
    testImplementation("org.robolectric:robolectric:4.14.1") // the service itself, on a simulated Android
}

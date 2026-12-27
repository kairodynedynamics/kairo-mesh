plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// the simulated Android of the service's tests, fetched by Gradle like any dependency: left to itself Robolectric
// downloads it while the tests run, and they fail when the server refuses
val robolectricAndroid: Configuration by configurations.creating { isTransitive = false }
val robolectricKlasoru = layout.buildDirectory.dir("robolectric-android")
val robolectricHazirla by tasks.registering(Sync::class) { from(robolectricAndroid); into(robolectricKlasoru) }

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
        all {
            it.dependsOn(robolectricHazirla)
            it.jvmArgs("-Duser.language=en", "-Duser.country=US")
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricKlasoru.get().asFile.path)
        }
    }
}

kotlin { explicitApi() } // everything a host can see is chosen, never leaked by accident

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // Android's org.json is a stub in local unit tests
    testImplementation("org.robolectric:robolectric:4.14.1") // the service itself, on a simulated Android
    robolectricAndroid("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7") // sdk 35, the newest robolectric 4.14.1 knows
}

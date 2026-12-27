import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kairodyne.mesh"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.kairodyne.mesh"
        minSdk = 29 // Android 10: foreground service types; see kairomesh/build.gradle.kts
        targetSdk = 36
        versionCode = 14
        versionName = "0.9.1"
        // An extra root that may approve authority codes. Release builds trust only the production root built into the
        // library, whose private half is kept offline; debug and demo builds also trust the public test root
        // (test/kok-test) so tests and emulators can mint codes.
        manifestPlaceholders["ekKok"] = ""
        // release: authority servers only over https; debug: also http, for the emulator test against 10.0.2.2
        manifestPlaceholders["cleartext"] = "false"
        manifestPlaceholders["kurum"] = ""
    }
    // the upload key lives outside the repository (internal/anahtarlar/android/imza.properties); without it the
    // release and demo builds come out unsigned, as in CI
    val imza = rootProject.file("../internal/anahtarlar/android/imza.properties").takeIf { it.exists() }
        ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (imza != null) create("yukleme") {
            storeFile = file(imza.getProperty("storeFile")); storePassword = imza.getProperty("storePassword")
            keyAlias = imza.getProperty("keyAlias"); keyPassword = imza.getProperty("keyPassword")
        }
    }
    // the public example authority (test/kurum-kodu-ornek.json): it has no server, so test calls go nowhere. A demo
    // with a live panel is built with -PtestKurumDosyasi (below)
    val demoKurum = "rgExj/KgKZhYcPxK/NqXSk3/nmndBd5JIsybQuPvEXg=;9sbrD4AbOZNuhvB+CDzzHS+lxvMaqOmg5eulfRvSH7k=;https://kurum.example;Test Kurumu (yalnız test);epNYkhZFP0A8TRWKthNdQg0KDvNv8fwfdUA2DI5r/v6Uz+3wXYe2jrn/WFPJ8+9MpXv1/zJNzndXsG1N5tPXBA=="
    // the central authority's code holds its server address, kept out of this public repo: read from the private key
    // folder at build time (the private menu, KAIROMESH.bat); without it the release build carries no authority
    val merkezKurum = rootProject.file("../internal/anahtarlar/afad/kurum-kodu.txt").takeIf { it.exists() }
        ?.readText()?.trim() ?: ""
    val testKoku = "mCZWxnPAXq0pTVoc5wwzaPbHgJvMARPQX626+hmR+zs="
    buildTypes {
        // the public build: one central authority for the whole country (regional dispatchers get their own panels
        // on the central server, src/kurum.js), approved by the production root
        getByName("release") {
            if (imza != null) signingConfig = signingConfigs.getByName("yukleme")
            // R8: smaller and renamed code, unused code and resources removed, and no log lines in the public build
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "kurallar.pro", "gunluksuz.pro")
            manifestPlaceholders["kurum"] = merkezKurum
        }
        getByName("debug") {
            manifestPlaceholders["ekKok"] = testKoku
            manifestPlaceholders["cleartext"] = "true"
            manifestPlaceholders["kurum"] = demoKurum
        }
        // the build handed out for demos: a release build (not debuggable, https only, no automation extras) whose
        // only authority is the built-in demo code. It trusts the test root because that is what approved that
        // code; nothing from outside can set another code, since the app has no field and takes no extras.
        create("demo") {
            initWith(getByName("release"))
            // keeps its log: the field test (docs/12) reads ranges and deliveries from it
            setProguardFiles(listOf(getDefaultProguardFile("proguard-android-optimize.txt"), file("kurallar.pro")))
            manifestPlaceholders["ekKok"] = testKoku
            // -PtestKurumDosyasi=<onaylı kod dosyası>: test sunucusuna bağlı deneme APK'sı (kod test köküyle onaylı olmalı)
            val testKurum = (findProperty("testKurumDosyasi") as String?)?.let { file(it).readText().trim() }
            manifestPlaceholders["kurum"] = testKurum ?: demoKurum
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { implementation(project(":kairomesh")) }

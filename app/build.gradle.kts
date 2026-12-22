import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Carga keystore.properties si existe (no se sube a git)
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) load(keystorePropertiesFile.inputStream())
}

android {
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("build/gis-fixtures"))
    namespace  = "com.act.geomapper"
    compileSdk = 35

    defaultConfig {
        applicationId         = "com.act.geomapper"
        minSdk                = 26
        targetSdk             = 35
        versionCode           = 3
        versionName           = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile     = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias      = keystoreProperties["keyAlias"] as String
                keyPassword   = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled   = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose     = true
        buildConfig = true
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // ── Compose BOM (gestiona versiones de todas las libs Compose) ──────────
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    // ── Lifecycle ────────────────────────────────────────────────────────────
    // lifecycle-runtime-compose expone collectAsStateWithLifecycle()
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.ktx)

    // ── Activity / Navigation ────────────────────────────────────────────────
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)

    // ── Core + Splash ────────────────────────────────────────────────────────
    implementation(libs.core.ktx)
    implementation(libs.core.splashscreen)
    implementation(libs.material)

    // ── DataStore ────────────────────────────────────────────────────────────
    implementation(libs.datastore.preferences)

    // ── Room ─────────────────────────────────────────────────────────────────
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // ── Coroutines ───────────────────────────────────────────────────────────
    implementation(libs.coroutines.android)

    // ── Mapa / Geometría ─────────────────────────────────────────────────────
    implementation(libs.osmdroid)
    implementation(libs.slf4j.android)
    implementation(libs.jts.core)
    implementation("org.locationtech.proj4j:proj4j:1.3.0")
    implementation("net.sf.geographiclib:GeographicLib-Java:2.0")

    // ── Imagen (logo splash) ─────────────────────────────────────────────────
    implementation(libs.coil.compose)

    // ── Debug ────────────────────────────────────────────────────────────────
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    // ── Test ─────────────────────────────────────────────────────────────────
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit.ext)
    androidTestImplementation("androidx.test:runner:1.6.2")
}

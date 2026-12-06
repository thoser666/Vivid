plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kover)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.vivid.core"

    lint {
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
        warningsAsErrors = true
    }
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("String", "API_BASE_URL", "\"http://10.0.2.2:8080\"")
        }
        getByName("release") {
            buildConfigField("String", "API_BASE_URL", "\"https://api.your-production-domain.com\"")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // =============================================================
    // HIER IST DIE WICHTIGE ÄNDERUNG
    buildFeatures {
        compose = true
        buildConfig = true // <-- DIESE ZEILE AKTIVIERT DIE BuildConfig-GENERIERUNG
    }
    // =============================================================

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Live-API-Test (LiveUpdateCheckTest) nur bei explizitem Aufruf aktivieren:
            // ./gradlew :core:testDebugUnitTest -PliveUpdateCheck=true
            if (providers.gradleProperty("liveUpdateCheck").orNull == "true") {
                it.systemProperty("liveUpdateCheck", "true")
            }
        }
    }
}

dependencies {
    // --- App-Abhängigkeiten (Implementation) ---
    implementation(libs.androidx.core.ktx)
    // api: core exports Compose APIs (incl. material3-window-size-class)
    // via api() - the BOM constraint must be exported too, otherwise the
    // lib resolves without a version on consumers (e.g. :data).
    api(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    api(libs.androidx.compose.material3.window.size)
    // api: die Icon-Button-Hülle (core/ui/components) gibt IconButtonColors in
    // ihrer Signatur weiter — Konsumenten brauchen dieselbe material3-Version.
    api(libs.androidx.compose.material3)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.timber)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.websockets)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.client.logging)
    // --- Ktor-Server (Web-Remote-Control über LAN) ---
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.content.negotiation)

    // --- Unit-Test-Abhängigkeiten (testImplementation) ---
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.ktor.server.test.host)
    // WebSockets-Plugin fuer den Ktor-Testserver: Echte OBS-WebSocket-
    // End-to-End-Tests (Client-Transport gegen localhost-Server).
    testImplementation(libs.ktor.server.websockets)
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.mockk)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.core.testing)

    implementation(project(":domain"))
}

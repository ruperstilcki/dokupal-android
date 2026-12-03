import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release version: `appVersion` in gradle.properties, or -PappVersion=1.2.3 (CI takes it from the
// git tag v1.2.3). The version code follows from it: 1.2.3 -> 10203, so every release counts up.
val appVersion: String = providers.gradleProperty("appVersion").get()
val appVersionCode: Int = run {
    val parts = appVersion.split('.').map { it.toIntOrNull() }
    require(parts.size == 3 && parts.all { it != null && it in 0..99 }) {
        "appVersion must look like 1.2.3 (each part 0-99), got '$appVersion'"
    }
    val (major, minor, patch) = parts.map { it!! }
    major * 10_000 + minor * 100 + patch
}

// Upload-key signing for release builds: keystore.properties next to this project (kept out of
// git), or SIGNING_* environment variables on CI. Without either, release builds are unsigned.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    keystoreProperties.getProperty(key) ?: providers.environmentVariable(env).orNull

android {
    // Working name. Both IDs must be replaced with the final brand before the first Play upload.
    namespace = "com.example.dokuflow"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.dokuflow"
        // androidx.pdf reading/rendering is supported down to API 28.
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            signingValue("storeFile", "SIGNING_STORE_FILE")?.let { path ->
                storeFile = rootProject.file(path)
                storePassword = signingValue("storePassword", "SIGNING_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "SIGNING_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
            // Whole-app R8 shrinking. Library keep rules plus app/proguard-rules.pro.
            optimization {
                enable = true
            }
            proguardFiles("proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            // Post-quantum tables pulled in by PDFBox's Bouncy Castle dependency (~8 MB);
            // DokuFlow never uses those algorithms.
            excludes += "org/bouncycastle/pqc/**"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.fragment.compose)
    implementation(libs.androidx.pdf.viewer.fragment)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)
    implementation(libs.mlkit.document.scanner)
    // Latin-script OCR; the model is installed once by Google Play services, not bundled.
    implementation(libs.mlkit.text.recognition)
    implementation(libs.reorderable)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    // The XML pull parser Android ships, for converter tests on the JVM.
    testImplementation(libs.kxml2)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}

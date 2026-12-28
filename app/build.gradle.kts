import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.passgestor"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.passgestor"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Só o que o core.aar traz: celular (arm64) e emulador (x86_64).
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // F7-01: chave de assinatura fora do repositório. Caminho em PASSGESTOR_KEYSTORE_PROPERTIES
    // ou ~/.passgestor/keystore.properties (storeFile, storePassword, keyAlias, keyPassword).
    // Sem o arquivo, o release sai sem assinatura e o build não quebra.
    val signingFile = (System.getenv("PASSGESTOR_KEYSTORE_PROPERTIES")?.let { File(it) }
        ?: File(System.getProperty("user.home"), ".passgestor/keystore.properties"))
        .takeIf { it.isFile }
    val signingProps = signingFile?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

    signingConfigs {
        if (signingFile != null && signingProps != null) {
            fun prop(name: String): String = signingProps.getProperty(name)?.takeIf { it.isNotBlank() }
                ?: throw GradleException("keystore.properties sem o campo '$name'")
            create("release") {
                // Caminho relativo vale a partir da pasta do keystore.properties, nunca do repositório.
                val store = File(prop("storeFile")).let { if (it.isAbsolute) it else File(signingFile.parentFile, it.path) }
                storeFile = store
                storePassword = prop("storePassword")
                keyAlias = prop("keyAlias")
                keyPassword = prop("keyPassword")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // Núcleo Go gerado por scripts/build-core.ps1
    implementation(files("libs/core.aar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    // Fase 5 (T1): ler QR do TOTP sem rede, sem Google Play Services nem ML Kit.
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
}

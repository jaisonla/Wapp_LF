plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Número da versão = número da execução do GitHub Actions (1 quando compilado em outro lugar)
val numeroVersao = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
// Assinatura fixa opcional (secret BATERIA_KEYSTORE_B64 no GitHub). Sem ela, usa a chave de depuração.
val arquivoAssinatura = rootProject.file("assinatura.jks")

android {
    namespace = "br.eng.jaison.bateria"
    compileSdk = 35

    defaultConfig {
        applicationId = "br.eng.jaison.bateria"
        minSdk = 24
        targetSdk = 35
        versionCode = numeroVersao
        versionName = "1.$numeroVersao"
    }

    signingConfigs {
        if (arquivoAssinatura.exists()) {
            create("fixa") {
                storeFile = arquivoAssinatura
                storePassword = System.getenv("BATERIA_KEYSTORE_SENHA")
                keyAlias = System.getenv("BATERIA_KEY_ALIAS") ?: "bateria"
                keyPassword = System.getenv("BATERIA_KEY_SENHA") ?: System.getenv("BATERIA_KEYSTORE_SENHA")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (arquivoAssinatura.exists()) signingConfigs.getByName("fixa") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}

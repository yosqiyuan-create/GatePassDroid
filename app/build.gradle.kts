import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// バージョンはここだけで管理する（versionCode は毎回 1 ずつ増やす）
val appVersionName = "1.2.1"
val appVersionCode = 6

// 署名：固定キーストア signing/gatepassdroid.keystore を毎回使う（同じキーなので上書き更新できる）。
// パスワードは signing/keystore.properties か、環境変数 GATEPASS_KEYSTORE_PASSWORD から読む。
val keystoreFile = rootProject.file("signing/gatepassdroid.keystore")
val keystoreProps = Properties().apply {
    val f = rootProject.file("signing/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val keystorePassword: String? = keystoreProps.getProperty("storePassword") ?: System.getenv("GATEPASS_KEYSTORE_PASSWORD")

android {
    namespace = "jp.urushihara.gatepassdroid"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.urushihara.gatepassdroid"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("fixed") {
            storeFile = keystoreFile
            storePassword = keystorePassword
            keyAlias = keystoreProps.getProperty("keyAlias") ?: "gatepassdroid"
            keyPassword = keystoreProps.getProperty("keyPassword") ?: keystorePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// 署名キーが無い時は、別のキーで作らずに止める（別のキーだと上書き更新できなくなるため）
tasks.matching { it.name.startsWith("package") }.configureEach {
    doFirst {
        if (!keystoreFile.exists() || keystorePassword.isNullOrEmpty()) {
            throw GradleException(
                "署名キー signing/gatepassdroid.keystore またはパスワードがありません。" +
                "プロジェクトの非公開フォルダ GatePassDroid-signing/ の2つのファイルを signing/ に置いてください。"
            )
        }
    }
}

// 外部ライブラリは使わない
dependencies {
}

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// Python 3.12+ в Chaquopy — только 64-битные ABI
val abis = setOf("arm64-v8a", "x86_64")

android {
    namespace = "com.artempcode.offlinetube"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.artempcode.offlinetube"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters.addAll(abis) }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Подпись релиза: keystore.properties в корне проекта или переменные окружения (для GitHub Actions)
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun secret(prop: String, env: String): String? = keystoreProps.getProperty(prop) ?: System.getenv(env)
    val releaseStore = secret("storeFile", "KEYSTORE_FILE")
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = secret("storePassword", "KEYSTORE_PASSWORD")
                keyAlias = secret("keyAlias", "KEY_ALIAS")
                keyPassword = secret("keyPassword", "KEY_PASSWORD")
            }
        }
    }

    lint { checkReleaseBuilds = false }

    buildTypes {
        release {
            signingConfig = if (releaseStore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            isMinifyEnabled = false // Chaquopy использует reflection; не минифицируем
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

    packaging {
        jniLibs {
            // ОБЯЗАТЕЛЬНО: libffmpeg.so запускается как процесс, его нужно распаковать на диск
            useLegacyPackaging = true
            pickFirsts += "**/libc++_shared.so"
        }
    }

    // libqjs.so (quickjs-ng) — запасной JS-рантайм для скачивания с cookies. Если положите готовые бинарники в
    // app/src/main/jniLibs/<abi>/libqjs.so — сборка из исходников пропускается.
    if (!file("src/main/jniLibs/arm64-v8a/libqjs.so").exists()) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*abis.toTypedArray())
            isUniversalApk = true
        }
    }
}

// Python для Chaquopy. Должен совпадать с Python, установленным на машине сборки (3.10 – 3.15).
// Если у вас, например, Python 3.12 — добавьте в gradle.properties: offlinetube.python=3.12
val pyVersion = (findProperty("offlinetube.python") as String?) ?: "3.13"
// Если Chaquopy не находит Python сам: offlinetube.buildPython=C:/Python313/python.exe
val pyExe = findProperty("offlinetube.buildPython") as String?

chaquopy {
    defaultConfig {
        version = pyVersion
        if (pyExe != null) buildPython(pyExe)
        pip {
            // yt-dlp ставится прямо при сборке — всегда свежая версия на день сборки
            install("yt-dlp")
        }
    }
}

val ytdlAndroid = "0.18.1"

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.datastore:datastore-preferences:1.1.7")

    val composeBom = platform("androidx.compose:compose-bom:2025.09.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.code.gson:gson:2.13.2")

    // Только утилита распаковки zip с поддержкой symlink'ов (ZipUtils). Сам ffmpeg лежит в app/src/main/jniLibs/
    implementation("io.github.junkfood02.youtubedl-android:common:$ytdlAndroid")
}

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun loadOptionalProperties(fileName: String): Properties = Properties().apply {
    val f = rootProject.file(fileName)
    if (f.isFile) {
        f.inputStream().use { load(it) }
    }
}

val keystoreProps = loadOptionalProperties("keystore.properties")
val localProps = loadOptionalProperties("local.properties")

fun resolveSigningValue(vararg keys: String): String? {
    for (key in keys) {
        System.getenv(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        keystoreProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        localProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        (project.findProperty(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
}

fun expandHomePath(rawPath: String): String =
    if (rawPath.startsWith("~/")) {
        System.getProperty("user.home") + rawPath.removePrefix("~")
    } else {
        rawPath
    }

val releaseStoreFilePath = resolveSigningValue("KEYSTORE_FILE", "RELEASE_STORE_FILE")?.let(::expandHomePath)
val releaseStoreFileObj = releaseStoreFilePath?.let { file(it) }
val releaseStorePassword = resolveSigningValue("KEYSTORE_PASSWORD", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias = resolveSigningValue("KEY_ALIAS", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = resolveSigningValue("KEY_PASSWORD", "RELEASE_KEY_PASSWORD") ?: releaseStorePassword
val hasReleaseSigning = releaseStoreFileObj != null &&
    releaseStoreFileObj.isFile &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrEmpty() &&
    !releaseKeyPassword.isNullOrEmpty()

android {
    namespace = "org.enpguard.app"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndkVersion.get()

    defaultConfig {
        applicationId = "org.enpguard.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 4
        versionName = "1.1.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFileObj
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Uncompressed 16 KB page-aligned native libraries (Android 15 / targetSdk 35)
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core-model"))
    implementation(project(":core-parser"))
    implementation(project(":core-configgen"))
    implementation(project(":core-storage"))
    implementation(project(":core-ipc"))
    implementation(project(":vpn-service"))
    implementation(project(":core-diagnostics"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
}

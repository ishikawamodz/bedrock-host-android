import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ishikawamodz.bedrockhost"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.ishikawamodz.bedrockhost"
        minSdk = 28
        //noinspection ExpiredTargetSdkVersion
        targetSdk = 28
        versionCode = 1
        versionName = "0.1.0-m3"

        val rootfsSha256 = (findProperty("ROOTFS_SHA256") as? String)?.takeIf { it.isNotBlank() }
            ?: System.getenv("ROOTFS_SHA256")?.takeIf { it.isNotBlank() }
            ?: "23bf8e134b518bcae2f1fb8cb3615841b15443f0560bc8e0a68a91ab2e4426ca"
        val playitSha256 = (findProperty("PLAYIT_SHA256") as? String)?.takeIf { it.isNotBlank() }
            ?: System.getenv("PLAYIT_SHA256")?.takeIf { it.isNotBlank() }
            ?: "b72725a627685e0064ba3c5ccf3ac5ba45278620e3fc1bba1bb5d9f8ec40a538"

        buildConfigField("String", "ROOTFS_SHA256", "\"$rootfsSha256\"")
        buildConfigField("String", "PLAYIT_SHA256", "\"$playitSha256\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.isFile) {
            keystorePropsFile.inputStream().use(::load)
        }
    }
    val customKeystorePath = keystoreProps.getProperty("keystoreFile")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    val customKeystoreFile = customKeystorePath?.let { path ->
        val candidate = file(path)
        if (candidate.isAbsolute) candidate else rootProject.file(path)
    }?.takeIf { it.isFile }
    val customKeystorePassword = keystoreProps.getProperty("keystorePassword")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val customKeyAlias = keystoreProps.getProperty("keyAlias")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
    val customKeyPassword = keystoreProps.getProperty("keyPassword")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }

    val customSigningConfig = if (
        customKeystoreFile != null &&
        customKeystorePassword != null &&
        customKeyAlias != null &&
        customKeyPassword != null
    ) {
        signingConfigs.create("custom") {
            storeFile = customKeystoreFile
            storePassword = customKeystorePassword
            keyAlias = customKeyAlias
            keyPassword = customKeyPassword
        }
    } else {
        null
    }

    buildTypes {
        debug {
            if (customSigningConfig != null) {
                signingConfig = customSigningConfig
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (customSigningConfig != null) {
                signingConfig = customSigningConfig
            }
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
        abortOnError = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.commons.compress)
    implementation(libs.androidx.datastore.preferences)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

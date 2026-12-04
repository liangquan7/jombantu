import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

// Safety guard: a release APK must never embed a dev API key — release builds
// are expected to run against the hosted proxy URL with a blank key.
gradle.taskGraph.whenReady {
    val isReleaseBuild = allTasks.any {
        it.name.contains("release", ignoreCase = true) ||
            (it.name == "assemble" && project.hasProperty("release"))
    }
    if (isReleaseBuild && !localProperties.getProperty("ILMU_API_KEY").isNullOrBlank()) {
        throw GradleException(
            "Do not embed ILMU_API_KEY in release APKs; leave it blank and use the hosted proxy URL."
        )
    }
}

android {
    namespace = "com.jombantu.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.jombantu.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        buildConfigField(
            "String",
            "API_BASE_URL",
            "\"${localProperties.getProperty("API_BASE_URL") ?: "https://jombantu-ilmu.jombantu-cloud.workers.dev/v1"}\""
        )
        buildConfigField(
            "String",
            "ILMU_API_KEY",
            "\"${localProperties.getProperty("ILMU_API_KEY") ?: ""}\""
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.material)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.biometric)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

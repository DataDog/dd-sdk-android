/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.configureCompileSdk
import com.datadog.gradle.config.configureFlavorForBenchmark
import com.datadog.gradle.config.java17
import com.datadog.gradle.plugin.InstrumentationMode

plugins {
    // Build
    id("com.android.application")
    alias(libs.plugins.composeCompilerPlugin)
    alias(libs.plugins.kotlinSPGradlePlugin)
    kotlin("plugin.serialization")
    id("kotlin-parcelize")
    id("datadogBuildConfig")
    id("ktlint")
    id("detekt-common")
    alias(libs.plugins.datadogGradlePlugin)
}

@Suppress("StringLiteralDuplication")
android {
    namespace = "com.datadog.sample.benchmark"
    configureCompileSdk()
    buildToolsVersion = AndroidConfig.BUILD_TOOLS_VERSION

    defaultConfig {
        minSdk = 24
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = AndroidConfig.VERSION.code
        versionName = AndroidConfig.VERSION.name

        buildFeatures {
            buildConfig = true
        }
        vectorDrawables.useSupportLibrary = true
        configureFlavorForBenchmark(project.rootDir)
    }
    compileOptions {
        java17()
    }

    buildFeatures {
        compose = true
        viewBinding = true
    }
    val bmPassword = System.getenv("BM_STORE_PASSWD")
    signingConfigs {
        if (bmPassword != null) {
            create("release") {
                storeFile = File(project.rootDir, "sample-benchmark.keystore")
                storePassword = bmPassword
                keyAlias = "dd-sdk-android"
                keyPassword = bmPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }

        getByName("release") {
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            isMinifyEnabled = true
            signingConfigs.findByName("release")?.let {
                signingConfig = it
            } ?: kotlin.run {
                signingConfig = signingConfigs.findByName("debug")
            }
        }

        // Release code (minified, not debuggable) for the :sample:benchmark-macro Macrobenchmark.
        // src/benchmark/AndroidManifest.xml marks it profileable so the benchmark can trace it.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

datadog {
    composeInstrumentation = InstrumentationMode.AUTO
}

dependencies {

    implementation(libs.kotlinRuntime)

    // Android dependencies
    implementation(libs.androidXRecyclerView)
    implementation(libs.bundles.androidXNavigation)
    implementation(libs.androidXCore)
    implementation(libs.androidXAppCompat)
    implementation(libs.androidXConstraintLayout)
    implementation(libs.androidXLifecycleCompose)
    implementation(libs.androidXRecyclerView)
    // Macrobenchmark installs baseline profiles through this; API 34+ devices need 1.4.0 or newer.
    implementation(libs.androidXProfileInstaller)
    implementation(libs.googleMaterial)
    implementation(libs.bundles.glide)
    implementation(libs.timber)
    implementation(platform(libs.androidXComposeSampleBom))
    implementation(libs.material3Android)
    implementation(libs.bundles.androidXCompose)
    implementation(libs.androidXComposeMaterialIconsCore)
    implementation(libs.androidXComposeUiToolingPreview)
    debugImplementation(libs.androidXComposeUiTooling)
    implementation(libs.coilCompose)
    implementation(libs.daggerLib)
    ksp(libs.daggerCompiler)
    ksp(libs.glideKsp)
    implementation(libs.coroutinesCore)
    implementation(libs.bundles.ktorClient)
    implementation(libs.kotlinxSerializationJson)
    implementation(project(":features:dd-sdk-android-logs"))
    implementation(project(":features:dd-sdk-android-rum"))
    implementation(project(":features:dd-sdk-android-trace"))
    implementation(project(":features:dd-sdk-android-trace-otel"))
    implementation(project(":features:dd-sdk-android-ndk"))
    implementation(project(":features:dd-sdk-android-webview"))
    implementation(project(":features:dd-sdk-android-session-replay"))
    implementation(project(":features:dd-sdk-android-session-replay-material"))
    implementation(project(":features:dd-sdk-android-session-replay-compose"))
    implementation(project(":features:dd-sdk-android-session-replay-text-detection"))
    implementation(project(":features:dd-sdk-android-profiling"))
    implementation(project(":integrations:dd-sdk-android-compose"))
    implementation(project(":integrations:dd-sdk-android-glide"))
    implementation(project(":integrations:dd-sdk-android-okhttp"))
    implementation(project(":tools:benchmark"))
    implementation(project(":dd-sdk-android-internal"))

    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
    testImplementation(libs.systemStubsJupiter)
    testImplementation(libs.ktorClientMock)
    testImplementation(libs.coroutinesTest)
}

datadogBuild {
    applyKotlinConfig()
    applyJunitConfig()
}

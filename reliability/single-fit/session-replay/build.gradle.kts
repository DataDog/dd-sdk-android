/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.java17

plugins {
    id("ktlint")
    id("com.android.application")
    id("datadogBuildConfig")
}

android {
    namespace = "com.datadog.android.sessionreplay.consumer"
    compileSdk = AndroidConfig.TARGET_SDK
    testBuildType = "release"

    defaultConfig {
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes.getByName("release") {
        isMinifyEnabled = true
        signingConfig = signingConfigs.getByName("debug")
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    compileOptions {
        java17()
    }
}

dependencies {
    implementation(project(":features:dd-sdk-android-session-replay"))
    implementation(libs.kotlinRuntime)
    implementation(libs.androidXCoreProtectionTest)

    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)
    // AndroidX Test's CLASS-retained annotation is needed for R8 library resolution only.
    androidTestCompileOnly(libs.errorProneAnnotations)
}

datadogBuild {
    applyKotlinConfig()
}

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
    namespace = "com.datadog.android.sessionreplay.textdetection.smoke"
    compileSdk = AndroidConfig.TARGET_SDK
    testBuildType = "release"

    defaultConfig {
        minSdk = 24
        targetSdk = AndroidConfig.TARGET_SDK
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes.getByName("release") {
        signingConfig = signingConfigs.getByName("debug")
    }

    compileOptions {
        java17()
    }
}

dependencies {
    implementation(project(":features:dd-sdk-android-session-replay-text-detection"))
    implementation(libs.kotlinRuntime)

    androidTestImplementation(project(":dd-sdk-android-internal"))
    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)
}

datadogBuild {
    applyKotlinConfig()
}

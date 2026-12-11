/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

plugins {
    id("com.android.application")
}

val sdkVersion = providers.gradleProperty("ddSdkVersion").getOrElse("3.17.0")

android {
    namespace = "com.datadog.flagsperf"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.datadog.flagsperf"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "DD_SDK_VERSION", "\"$sdkVersion\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Local benchmark build only: sign with the debug key so that adb can install it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation("com.datadoghq:dd-sdk-android-flags:$sdkVersion")
    implementation("com.datadoghq:dd-sdk-android-flags-openfeature:$sdkVersion")
    implementation("dev.openfeature:kotlin-sdk:0.6.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}

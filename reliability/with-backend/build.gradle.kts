/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.configureCompileSdk
import com.datadog.gradle.config.java17

plugins {
    // Build
    id("com.android.application")
    kotlin("plugin.serialization")
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("detekt-common")
}

android {

    configureCompileSdk()
    buildToolsVersion = AndroidConfig.BUILD_TOOLS_VERSION
    namespace = "com.datadog.android.reliability.withbackend"

    defaultConfig {
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        multiDexEnabled = true
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        if (project.hasProperty(com.datadog.gradle.Properties.USE_DESUGARING)) {
            isCoreLibraryDesugaringEnabled = true
        }
        java17()
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/jvm.kotlin_module",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES"
            )
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            testProguardFile("test-proguard-rules.pro")
        }
    }
}

dependencies {
    if (project.hasProperty(com.datadog.gradle.Properties.USE_DESUGARING)) {
        coreLibraryDesugaring(libs.androidDesugaringSdk)
    }
    implementation(libs.kotlinRuntime)

    constraints {
        implementation(libs.jetbrainsAnnotations) {
            because("Instrumentation tests share the app's resolved runtime versions")
        }
    }

    // Testing
    androidTestImplementation(libs.assertJ)
    androidTestImplementation(libs.bundles.integrationTests)
    androidTestImplementation(project(":features:dd-sdk-android-rum"))
    androidTestImplementation(libs.coroutinesCore)
    androidTestImplementation(libs.bundles.ktorClient)
    androidTestImplementation(libs.kotlinxSerializationJson)
    if (project.hasProperty(com.datadog.gradle.Properties.USE_API21_JAVA_BACKPORT)) {
        // AssertJ needs java.nio.file placeholders on API 24–25.
        androidTestImplementation(project(":tools:javabackport"))
    }
}

datadogBuild {
    applyKotlinConfig()
    applyJunitConfig()
}

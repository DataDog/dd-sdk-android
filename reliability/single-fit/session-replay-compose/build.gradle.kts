/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.library")
    alias(libs.plugins.composeCompilerPlugin)
    id("datadogBuildConfig")

    // Analysis tools
    id("test-pyramid-api-usage")
}

android {
    namespace = "com.datadog.android.sessionreplay.compose.integration"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        targetSdk = AndroidConfig.TARGET_SDK
    }
}

// Lint lacks this attribute and otherwise selects Compose desktop test artifacts.
configurations.matching { it.name.endsWith("AndroidTestLintChecksClasspath") }.configureEach {
    attributes.attribute(KotlinPlatformType.attribute, KotlinPlatformType.androidJvm)
}

dependencies {
    implementation(project(":features:dd-sdk-android-session-replay-compose"))
    implementation(libs.kotlinRuntime)

    implementation(platform(libs.androidXComposeBom))
    implementation(libs.bundles.androidXCompose)

    // Testing
    androidTestImplementation(testFixtures(project(":features:dd-sdk-android-session-replay")))
    androidTestImplementation(testFixtures(project(":features:dd-sdk-android-session-replay-compose")))
    androidTestImplementation(libs.androidXComposeUiTestJUnit4)
    androidTestImplementation(libs.androidXComposeUiTestManifest)
    androidTestImplementation(libs.bundles.integrationTests)
}

datadogBuild {
    applyAndroidLibraryConfig()
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
}

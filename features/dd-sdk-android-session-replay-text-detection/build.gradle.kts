/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.library")
    id("datadogBuildConfig")

    // Publish
    `maven-publish`
    signing
    id("org.jetbrains.dokka-javadoc")

    // Analysis tools
    id("binary-compatibility-validator")

    // Tests
    id("org.jetbrains.kotlinx.kover")
    id("unitTest")

    // Internal Generation
    id("apiSurface")
    id("aarMetadata")
    id("transitiveDependencies")
    id("verificationXml")
    id("detekt-conventions")
    id("test-pyramid-api-surface")
}

android {
    namespace = "com.datadog.android.sessionreplay.textdetection"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    api(project(":features:dd-sdk-android-session-replay"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(libs.kotlinRuntime)
    implementation(libs.litert) {
        // LiteRT's POM also brings lifecycle, coroutines, Guava and the Play libraries, for features this module does not use.
        exclude(group = "com.google.android.play")
        exclude(group = "com.google.guava")
        exclude(group = "org.jetbrains.kotlinx")
        exclude(group = "androidx.lifecycle")
    }

    testImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("jvm")
            )
        }
    }
    testImplementation(testFixtures(project(":dd-sdk-android-core")))

    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig(
        "Session Replay on-device text detection, used to mask visible text in " +
            "pixel-fallback captures before upload."
    )
}

// LiteRT requires API 24. Apply this after the shared library defaults.
android.defaultConfig.minSdk = 24

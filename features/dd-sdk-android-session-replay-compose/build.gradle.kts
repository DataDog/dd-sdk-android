/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.taskConfig
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.library")
    alias(libs.plugins.composeCompilerPlugin)
    id("datadogBuildConfig")

    // Publish
    `maven-publish`
    signing
    id("org.jetbrains.dokka-javadoc")

    // Analysis tools
    id("detekt-conventions")

    // Tests
    id("de.mobilej.unmock")
    id("org.jetbrains.kotlinx.kover")
    id("unitTest")

    // Internal Generation
    id("apiSurface")
    id("aarMetadata")
    id("transitiveDependencies")
    id("verificationXml")
    id("binary-compatibility-validator")
    id("test-pyramid-api-surface")
}

android {
    namespace = "com.datadog.android.sessionreplay.compose"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        targetSdk = AndroidConfig.TARGET_SDK
    }
    testFixtures {
        enable = true
    }
}

// Lint lacks this attribute and otherwise selects Compose desktop test artifacts.
configurations.matching { it.name.endsWith("AndroidTestLintChecksClasspath") }.configureEach {
    attributes.attribute(KotlinPlatformType.attribute, KotlinPlatformType.androidJvm)
}

dependencies {
    api(project(":features:dd-sdk-android-session-replay"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(libs.kotlinRuntime)
    implementation(libs.gson)
    compileOnly(libs.coilComposeBase) {
        isTransitive = false
    }
    compileOnly(libs.coil3ComposeCore) {
        isTransitive = false
    }

    implementation(platform(libs.androidXComposeBom))
    implementation(libs.bundles.androidXCompose)

    testImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("jvm")
            )
        }
    }
    testImplementation(testFixtures(project(":dd-sdk-android-core")))
    testImplementation(libs.coil3Core) {
        isTransitive = false
    }
    testImplementation(libs.coil3ComposeCore) {
        isTransitive = false
    }
    testImplementation(libs.coilCompose)
    androidTestImplementation(libs.androidXComposeUiTestJUnit4)
    androidTestImplementation(libs.androidXComposeUiTestManifest)
    androidTestImplementation(libs.bundles.integrationTests)
    testFixturesImplementation(testFixtures(project(":features:dd-sdk-android-session-replay")))
    testFixturesImplementation(platform(libs.androidXComposeBom))
    testFixturesImplementation(libs.androidXComposeUi)
    testFixturesImplementation(libs.kotlinRuntime)
    unmock(libs.robolectric)
}

unMock {
    keep("android.graphics.Color")
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig(
        "Session Replay Extension Support for Jetpack Compose."
    )
}

taskConfig<KotlinCompile> {
    compilerOptions {
        // This integration intentionally accesses Kotlin-internal Compose APIs via INVISIBLE_*
        // suppressions, which KGP 2.2 reports with the ERROR_SUPPRESSION diagnostic.
        freeCompilerArgs.add("-Xwarning-level=ERROR_SUPPRESSION:disabled")
    }
}

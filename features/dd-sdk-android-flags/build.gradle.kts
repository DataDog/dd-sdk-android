/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.createJsonModelsGenerationTask
import com.datadog.gradle.utils.registerFeatureFlagsFixturesTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // Build
    id("com.android.library")
    id("com.google.devtools.ksp")
    id("datadogBuildConfig")

    // Publish
    `maven-publish`
    signing
    id("org.jetbrains.dokka-javadoc")

    // Analysis tools
    id("ktlint")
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

createJsonModelsGenerationTask("generateFlagsInternalModelsFromJson") {
    inputDirPath = "src/main/json/flags"
    targetPackageName = "com.datadog.android.flags.internal.model"
    internalModels.set(true)
}

android {
    namespace = "com.datadog.android.flags"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

// The instrumented tests read the shared fixtures as assets.
androidComponents {
    onVariants { it.androidTest?.sources?.assets?.addStaticSourceDirectory("src/test/resources") }
}

dependencies {
    // datadog
    api(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))

    implementation(libs.gson)
    implementation(libs.kotlinRuntime)
    implementation(libs.okHttp)
    implementation(libs.androidXAnnotation)
    implementation(libs.androidXCollection)

    androidTestImplementation(libs.androidXTestCore)
    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)

    // Generate NoOp implementations
    ksp(project(":tools:noopfactory"))

    testImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("jvm")
            )
        }
    }
    testImplementation(testFixtures(project(":dd-sdk-android-core")))
    testImplementation(testFixtures(project(":dd-sdk-android-internal")))
    testImplementation(testFixtures(project(":features:dd-sdk-android-rum")))
    testImplementation(libs.okHttpMock)
    // Only the decoder tests compare with protobuf-java: the SDK has no protobuf dependency.
    testImplementation(libs.protobufJava)
    unmock(libs.robolectric)
}

unMock {
    keepStartingWith("org.json")
}

// The shared decoding vectors, the browser rules fixture and the response signing fixtures are git-ignored.
registerFeatureFlagsFixturesTask(
    "ufc-protobuf-decoding",
    "browser-rules",
    "response-signing-v1",
    "response-signing-feature-flags-v1",
    "response-signing-chain"
)

// The fixtures are also assets of the instrumented tests, so fetch them before the assets are merged.
tasks.named { it.startsWith("merge") && it.endsWith("AndroidTestAssets") }.configureEach {
    dependsOn("pullFeatureFlagsFixtures")
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig(
        "The Feature Flags integration feature to use with the Datadog monitoring " +
            "library for Android applications."
    )
}

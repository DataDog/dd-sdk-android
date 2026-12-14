/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.createJsonModelsGenerationTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.library")
    id("com.google.devtools.ksp")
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

createJsonModelsGenerationTask("generateFlagsInternalModelsFromJson") {
    inputDirPath = "src/main/json/flags"
    targetPackageName = "com.datadog.android.flags.internal.model"
    internalModels.set(true)
}

android {
    namespace = "com.datadog.android.flags"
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
    // Only tests use protobuf-java, to check the decoder and to encode shared cases. The SDK has no protobuf
    // dependency.
    testImplementation(libs.protobufJava)
    unmock(libs.robolectric)
}

unMock {
    keepStartingWith("org.json")
}

// The shared fixtures of ffe-system-test-data (decoding vectors, rules evaluation suites and precomputed evaluator
// cases) and the rules fixture of the browser SDK are git-ignored; fetch the pinned snapshots before unit test
// resources are processed.
val pullFeatureFlagsFixturesTask = tasks.register<Exec>("pullFeatureFlagsFixtures") {
    group = "verification"
    description = "Fetches shared feature flags fixtures at the pinned commit."
    workingDir = rootDir
    commandLine("python3", "ci/sync-feature-flags-precomputed-fixtures.py")
    // The script also bounds each fetch attempt; this bounds the whole task, including retries.
    timeout.set(Duration.ofMinutes(10))
    // The reliability module runs the same script, which writes every pin. One run at a time keeps them from
    // writing the same folders at once.
    mustRunAfter(":reliability:single-fit:flags:pullFeatureFlagsFixtures")
}

tasks.named { it.startsWith("process") && it.endsWith("UnitTestJavaRes") }.configureEach {
    dependsOn(pullFeatureFlagsFixturesTask)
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

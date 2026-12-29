/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.android.model.codegen.schema.ModelCodegenConfig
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
    inputDir.set(layout.projectDirectory.dir("src/main/json/flags"))
    targetPackageName.set("com.datadog.android.flags.internal.model")
    inputFiles.set(
        listOf(
            "assignment-authorization-error-response.json",
            "assignment.json",
            "assignments-response.json",
            "exposure-event-schema.json",
            "flag-evaluation-schema.json",
            "flags-state.json",
            "precomputed-assignments-request.json"
        ).map { file ->
            ModelCodegenConfig(
                file = inputDir.file(file).get().asFile,
                internalVisibility = true
            )
        }
    )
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

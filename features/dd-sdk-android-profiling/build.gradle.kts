/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("StringLiteralDuplication")

import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.gradle.utils.cloneRumEventsFormat
import com.datadog.gradle.utils.createJsonModelsGenerationTask
import com.datadog.gradle.utils.createRumEventsFormatCloneTask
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

android {
    namespace = "com.datadog.android.profiling"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    testFixtures {
        enable = true
    }
}

dependencies {
    api(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(libs.kotlinRuntime)
    implementation(libs.androidXCore)
    implementation(libs.gson)
    implementation(libs.okHttp)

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
    unmock(libs.robolectric)

    // Test Fixtures
    testFixturesImplementation(libs.kotlinRuntime)
    testFixturesImplementation(project(":dd-sdk-android-internal"))
    testFixturesImplementation(libs.androidXAnnotation)
}

unMock {
    keep("android.os.BaseBundle")
    keep("android.os.Bundle")
    keep("android.os.Parcel")
    keepStartingWith("com.android.internal.util.")
    keepStartingWith("android.util.")
    keep("android.content.ComponentName")
    keep("android.content.ContentProvider")
    keep("android.content.IContentProvider")
    keep("android.content.ContentProviderNative")
    keep("android.net.Uri")
    keep("android.os.Handler")
    keep("android.os.IMessenger")
    keep("android.os.Looper")
    keep("android.os.Message")
    keep("android.os.MessageQueue")
    keep("android.os.SystemProperties")
    keep("android.view.DisplayEventReceiver")
    keepStartingWith("org.json")
}

createRumEventsFormatCloneTask("cloneProfilingSchema") {
    cloneRumEventsFormat(
        project = project,
        subFolder = "schemas/profiling",
        destinationFolder = "src/main/json/profiling",
        excludedPrefixes = listOf("browser")
    )
}

createJsonModelsGenerationTask("generateProfilingModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/profiling/mobile"))
    targetPackageName.set("com.datadog.android.profiling.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(
                file = inputDir.file("profile-event-schema.json").get().asFile,
                nameOverride = "ProfileEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("profile-rum-metadata-event-schema.json").get().asFile,
                nameOverride = "RumMetadataEvent"
            )
        )
    )
    extraInputWatchDir = project.layout.projectDirectory.dir("src/main/json/profiling")
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig(minCompileSdk = 35)
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig(
        "The Profiling feature to use with the Datadog monitoring " +
            "library for Android applications."
    )
}

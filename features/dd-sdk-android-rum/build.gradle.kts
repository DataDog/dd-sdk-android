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
import java.nio.file.Paths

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
    defaultConfig {
        consumerProguardFiles(
            Paths.get(rootDir.path, "consumer-rules.pro").toString(),
            "consumer-rules.pro"
        )
    }

    namespace = "com.datadog.android.rum"

    testFixtures {
        enable = true
    }
}

dependencies {
    api(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(project(":features:dd-sdk-android-rum-internal"))
    implementation(libs.kotlinRuntime)
    implementation(libs.gson)
    implementation(libs.okHttp)

    // Android Instrumentation
    implementation(libs.androidXCollection)
    implementation(libs.androidXCore)
    implementation(libs.androidXMetrics)
    implementation(libs.bundles.androidXNavigation)
    implementation(libs.androidXRecyclerView)
    implementation(libs.androidXFragment)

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

    testImplementation(libs.okHttpMock)
    testImplementation(project(":features:dd-sdk-android-trace"))
    testImplementation(testFixtures(project(":dd-sdk-android-core")))
    testImplementation(testFixtures(project(":dd-sdk-android-internal")))
    testImplementation(testFixtures(project(":features:dd-sdk-android-trace")))
    unmock(libs.robolectric)

    // Test Fixtures
    testFixturesImplementation(testFixtures(project(":dd-sdk-android-core")))
    testFixturesImplementation(testFixtures(project(":dd-sdk-android-internal")))
    testFixturesImplementation(libs.kotlinRuntime)
    testFixturesImplementation(libs.bundles.jUnit5)
    testFixturesImplementation(libs.okHttp)
    testFixturesImplementation(libs.bundles.testTools)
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

createRumEventsFormatCloneTask("cloneRumSchema") {
    cloneRumEventsFormat(
        project = project,
        subFolder = "schemas/rum",
        destinationFolder = "src/main/json/rum"
    )
}

createRumEventsFormatCloneTask("cloneTelemetrySchema") {
    cloneRumEventsFormat(
        project = project,
        subFolder = "schemas/telemetry",
        destinationFolder = "src/main/json/telemetry"
    )
}

createJsonModelsGenerationTask("generateRumModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/rum"))
    targetPackageName.set("com.datadog.android.rum.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(
                file = inputDir.file("action-schema.json").get().asFile,
                nameOverride = "ActionEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("error-schema.json").get().asFile,
                nameOverride = "ErrorEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("resource-schema.json").get().asFile,
                nameOverride = "ResourceEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("view-schema.json").get().asFile,
                nameOverride = "ViewEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("long_task-schema.json").get().asFile,
                nameOverride = "LongTaskEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("vital-app-launch-schema.json").get().asFile,
                nameOverride = "VitalAppLaunchEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("vital-operation-step-schema.json").get().asFile,
                nameOverride = "VitalOperationStepEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("timeseries-memory-schema.json").get().asFile,
                nameOverride = "TimeseriesMemoryEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("timeseries-cpu-schema.json").get().asFile,
                nameOverride = "TimeseriesCpuEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("view_update-schema.json").get().asFile,
                nameOverride = "ViewUpdateEvent",
                generateConstructorDefaults = false
            )
        )
    )
}

createJsonModelsGenerationTask("generateTelemetryModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/telemetry"))
    targetPackageName.set("com.datadog.android.telemetry.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(file = inputDir.file("configuration-schema.json").get().asFile),
            ModelCodegenConfig(
                file = inputDir.file("debug-schema.json").get().asFile,
                nameOverride = "TelemetryDebugEvent"
            ),
            ModelCodegenConfig(
                file = inputDir.file("error-schema.json").get().asFile,
                nameOverride = "TelemetryErrorEvent"
            ),
            ModelCodegenConfig(file = inputDir.file("usage-schema.json").get().asFile)
        )
    )
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig(
        "The RUM feature to use with the Datadog monitoring " +
            "library for Android applications."
    )
}

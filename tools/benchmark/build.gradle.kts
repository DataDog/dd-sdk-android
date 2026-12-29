/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.PublishingDestination
import com.datadog.gradle.config.configureCompileSdk
import com.datadog.gradle.config.java11
import com.datadog.gradle.utils.createJsonModelsGenerationTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // Build
    id("com.android.library")
    id("datadogBuildConfig")
    id("ktlint")
    id("detekt-common")

    // Publishing
    `maven-publish`
    signing
}

android {
    configureCompileSdk()
    defaultConfig {
        minSdk = AndroidConfig.MIN_SDK
    }
    namespace = "com.datadog.tools.benchmark"
    compileOptions {
        java11()
    }
}

dependencies {
    implementation(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(libs.kotlinRuntime)
    implementation(libs.okHttp)
    implementation(libs.openTelemetryApi)
    implementation(libs.openTelemetrySdk)
    implementation(libs.gson)
    testImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("jvm")
            )
        }
    }

    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
}

createJsonModelsGenerationTask("generateTraceModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json"))
    targetPackageName.set("com.datadog.benchmark.internal.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(file = inputDir.file("span-schema.json").get().asFile)
        )
    )
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyJunitConfig()
    applyAndroidLibraryConfig()
    applyPublishingConfig(
        projectDescription = "An internal benchmarking tool to measure the overhead of Datadog SDK",
        customArtifactId = "dd-sdk-android-benchmark-internal",
        destination = PublishingDestination.INTERNAL
    )
}

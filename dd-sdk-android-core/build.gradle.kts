/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("StringLiteralDuplication")

import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.BuildConfigPropertiesKeys
import com.datadog.gradle.config.GradlePropertiesKeys
import com.datadog.gradle.utils.GitHashValueSource
import com.datadog.gradle.utils.createJsonModelsGenerationTask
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

createJsonModelsGenerationTask("generateRemoteConfigModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/rc"))
    targetPackageName.set("com.datadog.android.core.internal.remote.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(
                file = inputDir.file("android.json").get().asFile,
                nameOverride = "RemoteConfiguration"
            )
        )
    )
}

// Separate task: only this model is internal, RemoteConfiguration is used by other modules.
createJsonModelsGenerationTask("generateRemoteConfigLastUsedRecordModelFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/rc"))
    targetPackageName.set("com.datadog.android.core.internal.remote.model")
    inputFiles.set(
        listOf(
            ModelCodegenConfig(
                file = inputDir.file("last_used_record.json").get().asFile,
                nameOverride = "RemoteConfigLastUsedRecord",
                internalVisibility = true
            )
        )
    )
}

/**
 * Checks whether logcat logs should be enabled when building the release version of the library.
 * @return true if logcat logs should be enabled
 */
fun isLogEnabledInRelease(): String {
    return project.findProperty(GradlePropertiesKeys.FORCE_ENABLE_LOGCAT) as? String ?: "false"
}

android {
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        buildFeatures {
            buildConfig = true
        }
        buildConfigField(
            "int",
            "SDK_VERSION_CODE",
            "${AndroidConfig.VERSION.code}"
        )
        buildConfigField(
            "String",
            "SDK_VERSION_NAME",
            "\"${AndroidConfig.VERSION.name}\""
        )
        buildConfigField(
            "String",
            "SDK_COMMIT_SHA1",
            // make it more friendly to configuration cache
            "\"${providers.of(GitHashValueSource::class) { }.get()}\""
        )
    }

    namespace = "com.datadog.android"

    buildTypes {
        getByName("release") {
            buildConfigField(
                "Boolean",
                BuildConfigPropertiesKeys.LOGCAT_ENABLED,
                isLogEnabledInRelease()
            )
        }

        getByName("debug") {
            buildConfigField(
                "Boolean",
                BuildConfigPropertiesKeys.LOGCAT_ENABLED,
                "true"
            )
        }
    }

    testFixtures {
        enable = true
    }
}

dependencies {
    implementation(libs.kotlinRuntime)

    // Network
    implementation(libs.okHttp)
    implementation(libs.gson)
    implementation(libs.kronosNTP)

    // Android Instrumentation
    implementation(libs.androidXAnnotation)
    implementation(libs.androidXWorkManager)

    implementation(project(":dd-sdk-android-internal"))

    // Generate NoOp implementations
    ksp(project(":tools:noopfactory"))

    // Lint rules
    lintPublish(project(":tools:lint"))

    // Testing
    testImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("jvm")
            )
        }
    }
    testImplementation(testFixtures(project(":dd-sdk-android-internal")))
    unmock(libs.robolectric)

    // Test Fixtures
    testFixturesImplementation(libs.kotlinRuntime)
    testFixturesImplementation(libs.bundles.jUnit5)
    testFixturesImplementation(libs.okHttp)
    testFixturesImplementation(libs.bundles.testTools)
    testFixturesImplementation(project(":dd-sdk-android-internal"))
    testFixturesImplementation(testFixtures(project(":dd-sdk-android-internal")))
}

unMock {
    keep("android.os.BaseBundle")
    keep("android.os.Bundle")
    keep("android.os.Parcel")
    keepStartingWith("com.android.internal.util.")
    keepStartingWith("android.util.")
    keep("android.content.ComponentName")
    keep("android.os.Looper")
    keep("android.os.MessageQueue")
    keep("android.os.SystemProperties")
    keepStartingWith("org.json")
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
    applyJavadocConfig()
    applyPublishingConfig("Datadog monitoring library for Android applications.")
}

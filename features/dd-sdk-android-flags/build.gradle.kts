/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.createJsonModelsGenerationTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")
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
    androidTestImplementation(project(":features:dd-sdk-android-flags-rust"))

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
    // The JNI class of the Rust core; its host library comes from -Pdd.flags.rustHostLibraryDir (see RustTestCore).
    testImplementation(project(":features:dd-sdk-android-flags-rust"))
    unmock(libs.robolectric)
}

unMock {
    keepStartingWith("org.json")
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

// Shared response-signing fixtures are git-ignored. The single-fit task fetches every pinned source, so one task
// owns the destinations and parallel builds do not write them twice.
tasks.matching {
    (it.name.startsWith("process") && it.name.endsWith("UnitTestJavaRes")) ||
        (it.name.startsWith("merge") && it.name.endsWith("AndroidTestAssets"))
}.configureEach {
    dependsOn(":reliability:single-fit:flags:pullFeatureFlagsFixtures")
}

// Runs the conformance tests also with VerifierImplementation.RUST, on a host build of the Rust core.
providers.gradleProperty("dd.flags.rustHostLibraryDir").orNull?.let { folder ->
    tasks.withType<Test>().configureEach {
        systemProperty("java.library.path", folder)
        systemProperty("dd.flags.rustHostLibraryDir", folder)
    }
}

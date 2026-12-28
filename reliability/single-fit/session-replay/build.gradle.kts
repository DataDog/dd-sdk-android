/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("ktlint")
    id("com.android.library")
    id("datadogBuildConfig")
    id("test-pyramid-api-usage")
}

android {
    namespace = "com.datadog.android.sessionreplay.integration"
    testBuildType = "release"
}

dependencies {
    testImplementation(project(":dd-sdk-android-core"))
    testImplementation(project(":dd-sdk-android-internal"))
    testImplementation(project(":features:dd-sdk-android-session-replay"))
    testImplementation(libs.kotlinRuntime)
    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
}

// Exercise internal state machines together without adding SDK API solely for tests.
tasks.withType<KotlinCompile>().configureEach {
    val replayBuildType = if (name.contains("Release")) "Release" else "Debug"
    val replayClasses = providers.provider {
        project(":features:dd-sdk-android-session-replay").tasks.named("bundleLibCompileToJar$replayBuildType")
            .get().outputs.files.singleFile
    }
    val coreClasses = providers.provider {
        project(":dd-sdk-android-core").tasks.named("bundleLibCompileToJar$replayBuildType")
            .get().outputs.files.singleFile
    }
    compilerOptions.freeCompilerArgs.add(
        replayClasses.zip(coreClasses) { replay, core -> "-Xfriend-paths=${replay.absolutePath},${core.absolutePath}" }
    )
}

datadogBuild {
    applyAndroidLibraryConfig()
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyJunitConfig()
}

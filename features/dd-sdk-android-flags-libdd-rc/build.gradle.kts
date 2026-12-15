/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration

// SPIKE, not published. libdd-rc (Rust) verifier for signed precomputed assignments. See README.md.

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.library")
    id("datadogBuildConfig")

    // Tests
    id("unitTest")
}

// Prebuilt .so files come from rust/build-android.sh <variant>.
val rustVariant = providers.gradleProperty("libddRcVariant").getOrElse("nonfips-small")
val rustDir = file("rust")
val hostTargetDir = rustDir.resolve("target-host")
val fixturesDir = file("fixtures")

// The vectors are git-ignored. Fetch the snapshot pinned in ci/feature-flags-precomputed-fixtures.json
// (source "rc-detached-signing", from DataDog/ffe-system-test-data response-signing/rc-detached/, without keys/).
val pullFeatureFlagsFixturesTask = tasks.register<Exec>("pullFeatureFlagsFixtures") {
    group = "verification"
    description = "Fetches shared feature flags fixtures at the pinned commit."
    workingDir = rootDir
    commandLine("python3", "ci/sync-feature-flags-precomputed-fixtures.py")
    timeout.set(Duration.ofMinutes(10))
}

tasks.named { it.startsWith("merge") && it.endsWith("AndroidTestAssets") }.configureEach {
    dependsOn(pullFeatureFlagsFixturesTask)
}

android {
    namespace = "com.datadog.android.flags.libddrc"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    sourceSets {
        getByName("main").jniLibs.srcDir(file("build/jniLibs/$rustVariant"))
        getByName("androidTest").assets.srcDir(fixturesDir)
        getByName("test").kotlin.srcDir("src/sharedTest/kotlin")
        getByName("androidTest").kotlin.srcDir("src/sharedTest/kotlin")
    }

    testOptions {
        unitTests.all {
            it.dependsOn("cargoHostBuild", pullFeatureFlagsFixturesTask)
            it.systemProperty("java.library.path", hostTargetDir.resolve("release").absolutePath)
            it.systemProperty("fixtures.dir", fixturesDir.absolutePath)
        }
    }
}

// Host build of the same Rust crate, for JVM unit tests.
tasks.register<Exec>("cargoHostBuild") {
    workingDir = rustDir
    commandLine(
        "cargo", "build", "--release", "--lib",
        "--no-default-features", "--features", "non-fips",
        "--target-dir", hostTargetDir.absolutePath
    )
}

dependencies {
    implementation(libs.kotlinRuntime)
    implementation(libs.okHttp)

    testImplementation(libs.gson)
    androidTestImplementation(libs.gson)
    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)
}

datadogBuild {
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyAndroidLibraryConfig()
    applyJunitConfig()
}

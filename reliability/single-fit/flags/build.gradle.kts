/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration

plugins {
    // Build
    id("com.android.library")
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("test-pyramid-api-usage")

    // Tests
    id("de.mobilej.unmock")
}

android {
    namespace = "com.datadog.android.flags.integration"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    implementation(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(project(":features:dd-sdk-android-rum"))
    implementation(project(":features:dd-sdk-android-flags"))
    implementation(project(":features:dd-sdk-android-flags-openfeature"))
    androidTestImplementation(libs.elmyrJUnit4)
    androidTestImplementation(libs.openFeatureKotlinSdk)
    androidTestImplementation(libs.coroutinesCore)
    androidTestImplementation(libs.androidXTestCore)
    androidTestImplementation(libs.androidXTestRunner)
    androidTestImplementation(libs.androidXTestJUnitExt)
    androidTestImplementation(libs.okHttpMock)
    testImplementation(libs.openFeatureKotlinSdk)
    testImplementation(libs.coroutinesTest)
    implementation(libs.kotlinRuntime)

    // Testing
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
    testImplementation(project(":reliability:stub-core"))
    testImplementation(libs.coroutinesTest)
    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
    testImplementation(libs.okHttp)
    testImplementation(libs.gson)
    testImplementation(libs.coroutinesCore)
    unmock(libs.robolectric)
}

unMock {
    keepStartingWith("android.os")
    keepStartingWith("org.json")
    keep("android.util.LruCache")
}

datadogBuild {
    applyAndroidLibraryConfig()
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyJunitConfig()
}

// Shared feature flags conformance fixtures are git-ignored; fetch the pinned snapshot before unit test resources are processed.
val pullFeatureFlagsFixturesTask = tasks.register<Exec>("pullFeatureFlagsFixtures") {
    group = "verification"
    description = "Fetches shared feature flags fixtures at the pinned commit."
    workingDir = rootDir
    commandLine("python3", "ci/sync-feature-flags-precomputed-fixtures.py", "--only", "precomputed-assignments")
    // The script also bounds each fetch attempt; this bounds the whole task, including retries.
    timeout.set(Duration.ofMinutes(10))
    // The pin and the script decide the files, so Gradle skips the task or restores it from the build cache.
    inputs.file(rootDir.resolve("ci/feature-flags-precomputed-fixtures.json"))
    inputs.file(rootDir.resolve("ci/sync-feature-flags-precomputed-fixtures.py"))
    outputs.dir(layout.projectDirectory.dir("src/test/resources/precomputed"))
    outputs.cacheIf { true }
}

// Gradle does not rerun the fetch when a file in its folder changes, so this task checks the folder offline. Its
// input is the folder content, so it runs again after any change there.
val verifyFeatureFlagsFixturesTask = tasks.register<Exec>("verifyFeatureFlagsFixtures") {
    group = "verification"
    description = "Verifies the feature flags fixtures against the pin, without networking."
    workingDir = rootDir
    commandLine(
        "python3",
        "ci/sync-feature-flags-precomputed-fixtures.py",
        "--verify",
        "--only",
        "precomputed-assignments"
    )
    inputs.files(pullFeatureFlagsFixturesTask)
    inputs.file(rootDir.resolve("ci/feature-flags-precomputed-fixtures.json"))
    inputs.file(rootDir.resolve("ci/sync-feature-flags-precomputed-fixtures.py"))
    val stamp = layout.buildDirectory.file("fixtures/precomputed-assignments.verified")
    outputs.file(stamp)
    doLast { stamp.get().asFile.writeText("verified\n") }
}

tasks.named { it.startsWith("process") && it.endsWith("UnitTestJavaRes") }.configureEach {
    dependsOn(verifyFeatureFlagsFixturesTask)
}

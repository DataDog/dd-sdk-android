/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.fixtureSnapshotMatches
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
    commandLine(
        "python3",
        "ci/sync-feature-flags-precomputed-fixtures.py",
        "--only",
        "precomputed-assignments",
        "--only",
        "single-fit-response-signing-chain"
    )
    // The script also bounds each fetch attempt; this bounds the whole task, including retries.
    timeout.set(Duration.ofMinutes(10))
    // The pin and the script decide the files, so Gradle skips the task or restores it from the build cache.
    inputs.file(rootDir.resolve("ci/feature-flags-precomputed-fixtures.json"))
    inputs.file(rootDir.resolve("ci/sync-feature-flags-precomputed-fixtures.py"))
    // The signing tests read their own copy of the response-signing chain credentials, so this module does not
    // depend on the folder or the task of the flags module.
    val manifest = rootDir.resolve("ci/feature-flags-precomputed-fixtures.json")
    val fixtures = mapOf(
        "precomputed-assignments" to "precomputed",
        "single-fit-response-signing-chain" to "response-signing-chain"
    ).mapValues { (_, folder) -> layout.projectDirectory.dir("src/test/resources/$folder").asFile }
    fixtures.values.forEach { outputs.dir(it) }
    // Gradle does not see an added file, so the task also runs when a folder differs from its SOURCE.json.
    // A folder of another pin, for example from another branch, also makes the task run again.
    outputs.upToDateWhen { fixtures.all { (source, folder) -> fixtureSnapshotMatches(folder, manifest, source) } }
    outputs.cacheIf { true }
}

tasks.named { it.startsWith("process") && it.endsWith("UnitTestJavaRes") }.configureEach {
    dependsOn(pullFeatureFlagsFixturesTask)
}

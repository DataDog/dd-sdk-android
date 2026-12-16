/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.createJsonModelsGenerationTask
import com.datadog.gradle.utils.fixtureSnapshotMatches
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration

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

// Shared response-signing fixtures are git-ignored. This task fetches only the sources of this module, so it never
// writes the folder of another module's task.
val pullResponseSigningFixturesTask = tasks.register<Exec>("pullResponseSigningFixtures") {
    group = "verification"
    description = "Fetches the response signing fixtures at the pinned commits."
    workingDir = rootDir
    commandLine(
        "python3",
        "ci/sync-feature-flags-precomputed-fixtures.py",
        "--only",
        "response-signing-v1",
        "--only",
        "response-signing-feature-flags-v1",
        "--only",
        "response-signing-chain"
    )
    // The script also bounds each fetch attempt; this bounds the whole task, including retries.
    timeout.set(Duration.ofMinutes(10))
    // The pin and the script decide the files, so Gradle skips the task or restores it from the build cache.
    inputs.file(rootDir.resolve("ci/feature-flags-precomputed-fixtures.json"))
    inputs.file(rootDir.resolve("ci/sync-feature-flags-precomputed-fixtures.py"))
    val manifest = rootDir.resolve("ci/feature-flags-precomputed-fixtures.json")
    // Each folder has the name of its source in the manifest.
    val sources = listOf("response-signing-v1", "response-signing-feature-flags-v1", "response-signing-chain")
    val fixtures = sources.associateWith { layout.projectDirectory.dir("src/test/resources/$it").asFile }
    fixtures.values.forEach { outputs.dir(it) }
    // Gradle does not see an added file, so the task also runs when a folder differs from its SOURCE.json.
    // A folder of another pin, for example from another branch, also makes the task run again.
    outputs.upToDateWhen { fixtures.all { (source, folder) -> fixtureSnapshotMatches(folder, manifest, source) } }
    outputs.cacheIf { true }
}

tasks.named {
    (it.startsWith("process") && it.endsWith("UnitTestJavaRes")) ||
        (it.startsWith("merge") && it.endsWith("AndroidTestAssets"))
}.configureEach {
    dependsOn(pullResponseSigningFixturesTask)
}

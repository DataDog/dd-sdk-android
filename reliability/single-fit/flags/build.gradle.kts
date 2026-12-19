/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.utils.fixtureSnapshotMatches
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.time.Duration

plugins {
    // Build
    id("com.android.library")
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("detekt-common")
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

/**
 * The pin check of a fixture snapshot. It is an object, so the configuration cache can store the up-to-date check
 * without a reference to this script.
 */
object FixturePin {
    /**
     * True when the `SOURCE.json` of [folder] records the commit and the path that [manifest] pins for the source
     * [sourceName], or when [folder] has no `SOURCE.json`. So a snapshot of another pin, for example from another
     * branch, makes the fetch run again, also when its files match its own record.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Any read or parse failure means "run the task".
    fun matches(folder: File, manifest: File, sourceName: String): Boolean {
        val recordFile = folder.resolve("SOURCE.json")
        if (!recordFile.exists()) return true
        return try {
            val record = JsonSlurper().parse(recordFile) as Map<*, *>
            val sources = (JsonSlurper().parse(manifest) as Map<*, *>)["sources"] as List<*>
            val source = sources.map { it as Map<*, *> }.single { it["name"] == sourceName }
            record["commit"] == source["commit"] && (record["source"] as Map<*, *>)["path"] == source["path"]
        } catch (e: Exception) {
            false
        }
    }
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
    @Suppress("MagicNumber")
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
    outputs.upToDateWhen {
        fixtures.all { (source, folder) ->
            fixtureSnapshotMatches(folder) && FixturePin.matches(folder, manifest, source)
        }
    }
    outputs.cacheIf { true }
}

tasks.named { it.startsWith("process") && it.endsWith("UnitTestJavaRes") }.configureEach {
    dependsOn(pullFeatureFlagsFixturesTask)
}

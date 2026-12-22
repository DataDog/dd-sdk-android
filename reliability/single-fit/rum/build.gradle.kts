/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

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
    namespace = "com.datadog.android.rum.integration"
}

dependencies {
    implementation(project(":dd-sdk-android-core"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(project(":features:dd-sdk-android-rum"))
    implementation(libs.kotlinRuntime)
    implementation(libs.bundles.androidXNavigation)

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
    testImplementation(testFixtures(project(":features:dd-sdk-android-rum")))
    testImplementation(project(":reliability:stub-core"))
    testImplementation(libs.bundles.androidXNavigation)
    testImplementation(libs.androidXWorkManager)
    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
    testImplementation(libs.okHttp)
    testImplementation(libs.gson)
    unmock(libs.robolectric)
}

tasks.withType<KotlinJvmCompile>().configureEach {
    if (name.endsWith("UnitTestKotlin")) {
        val friendBuildDirs = listOf("dd-sdk-android-core", "dd-sdk-android-internal")
            .map { rootDir.resolve("$it/build") }
        friendPaths.from(libraries.filter { file -> friendBuildDirs.any { file.startsWith(it) } })
    }
}

unMock {
    keepStartingWith("android.os")
    keepStartingWith("org.json")
}

datadogBuild {
    applyAndroidLibraryConfig()
    applyKotlinConfig(jvmBytecodeTarget = JvmTarget.JVM_11)
    applyJunitConfig()
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    // Build
    id("org.jetbrains.kotlin.jvm")
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("detekt-common")
}

dependencies {
    compileOnly(libs.detektApi)

    testImplementation(libs.bundles.jUnit5)
    testImplementation(libs.bundles.testTools)
    testImplementation(libs.detektTest)
}

val kotlinVersion = KotlinVersion.KOTLIN_2_4

datadogBuild {
    applyKotlinConfig(
        kotlinApiVersion = kotlinVersion,
        kotlinLanguageVersion = kotlinVersion
    )
    applyJunitConfig()
}

tasks.withType<Detekt>().configureEach {
    apiVersion.set(kotlinVersion.version)
    languageVersion.set(kotlinVersion.version)
}

tasks.withType<DetektCreateBaselineTask>().configureEach {
    apiVersion.set(kotlinVersion.version)
    languageVersion.set(kotlinVersion.version)
}

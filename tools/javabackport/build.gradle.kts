/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

plugins {
    // Build
    id("org.jetbrains.kotlin.jvm")
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("detekt-common")
}

dependencies {
    implementation(libs.kotlinRuntime)
}

datadogBuild {
    applyKotlinConfig()
}

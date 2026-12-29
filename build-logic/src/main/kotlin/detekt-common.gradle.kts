/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.configureDetekt
import dev.detekt.gradle.Detekt

plugins {
    id("dev.detekt")
}

configureDetekt()

detekt {
    // The sample and benchmark modules share Kotlin sources between debug and release.
    ignoredBuildTypes.add("release")
}

tasks.withType<Detekt>().configureEach {
    val buildDirectory = layout.buildDirectory
    exclude { it.file.startsWith(buildDirectory.get().asFile) }
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/** The JDK toolchain version, read from the `jdk` entry of the version catalog. */
internal fun Project.jdkVersion(): Int {
    return extensions.getByType<VersionCatalogsExtension>()
        .named("libs")
        .findVersion("jdk")
        .orElseThrow { IllegalStateException("No `jdk` version found in the version catalog") }
        .requiredVersion
        .toInt()
}

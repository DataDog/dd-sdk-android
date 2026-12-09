/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.java.TargetJvmEnvironment

plugins {
    id("org.jlleitschuh.gradle.ktlint")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

// KtLint runs on a standard JVM even when it checks an Android project.
// Remove this workaround once https://github.com/JLLeitschuh/ktlint-gradle/pull/1155 ships.
configurations.named { it.startsWith("ktlint") }.configureEach {
    attributes.attribute(
        TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
        objects.named(TargetJvmEnvironment.STANDARD_JVM)
    )
}

ktlint {
    version = provider { libs.findVersion("ktlint").get().requiredVersion }
    filter {
        exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }
    }
}

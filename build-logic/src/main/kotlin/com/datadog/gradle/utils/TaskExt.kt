/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

private val TEST_COMPILE_TASK_MARKERS = listOf("UnitTest", "AndroidTest", "TestFixtures")

/**
 * @return true if the task compiles unit test, instrumented test or test fixtures sources, judging by its name
 * (e.g. `compileDebugUnitTestKotlin`, `compileDebugAndroidTestKotlin`, `compileReleaseTestFixturesKotlin`).
 */
internal fun KotlinCompilationTask<KotlinJvmCompilerOptions>.isTestCompileTask(): Boolean {
    return TEST_COMPILE_TASK_MARKERS.any { name.contains(it) }
}

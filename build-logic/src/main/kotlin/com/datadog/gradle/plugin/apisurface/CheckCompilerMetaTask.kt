/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.apisurface

import com.datadog.gradle.plugin.CheckGeneratedFileTask
import org.gradle.api.tasks.CacheableTask

@CacheableTask
abstract class CheckCompilerMetaTask : CheckGeneratedFileTask(
    updateTaskName = ApiSurfacePlugin.TASK_GEN_COMPILER_METADATA
) {
    init {
        group = "datadog"
        description = "Check the compiler metadata of the library"
    }
}

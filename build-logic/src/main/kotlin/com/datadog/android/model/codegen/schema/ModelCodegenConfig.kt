/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.io.File

data class ModelCodegenConfig(
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val file: File,
    @get:Input
    @get:Optional
    val nameOverride: String? = null,
    @get:Input
    val internalVisibility: Boolean = false,
    @get:Input
    val generateConstructorDefaults: Boolean = true
)

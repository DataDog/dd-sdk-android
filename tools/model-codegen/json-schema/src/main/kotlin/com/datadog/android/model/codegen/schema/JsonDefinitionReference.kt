/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import java.io.File

internal data class JsonDefinitionReference(
    val typeName: String,
    val definition: JsonDefinition,
    val fromFile: File
)

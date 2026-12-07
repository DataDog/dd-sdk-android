/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import java.io.Serializable

/** Generation options for one schema root and its nested types. */
data class ModelCodegenConfig(
    val json: Boolean = false,
    val builder: Boolean = false,
    val name: String = "",
    val constructorVisibility: ConstructorVisibility = ConstructorVisibility.PRIVATE
) : Serializable

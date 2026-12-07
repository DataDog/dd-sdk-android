/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ClassName

/**
 * Controls optional runtime support without requiring classpath inspection in the generator.
 *
 * @param jsonSupportName Overrides the helper name; null derives a name from the model graph.
 */
data class GenerationOptions(
    val supportsOrgJson: Boolean = false,
    val jsonSupportName: ClassName? = null
)

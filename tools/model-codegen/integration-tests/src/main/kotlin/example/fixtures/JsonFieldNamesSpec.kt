/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(json = true, builder = true, name = "JsonFieldNames")
private class JsonFieldNamesSpec(
    val json: String,
    val reservedNames: String,
    val additionalValues: String,
    val key: String,
    val element: String,
    val error: String,
    val loadingTime: Long?,
    val items: List<String>,
    val measurements: Map<String, Long>,
    val `when`: String,
    @AdditionalProperties val extras: Map<String, Any?>
)

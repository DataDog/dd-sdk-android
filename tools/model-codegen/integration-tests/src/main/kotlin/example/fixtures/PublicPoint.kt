/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(
    json = true,
    builder = true,
    name = "PublicPoint",
    constructorVisibility = ConstructorVisibility.PRIVATE
)
private class PublicPointSpec(
    /**
     * The X axis.
     */
    val x: Int,
    /**
     * The Y axis.
     */
    val y: Int?,
    /**
     * Other properties.
     */
    @param:AdditionalProperties val additionalProperties: MutableMap<String, Any?>,
)

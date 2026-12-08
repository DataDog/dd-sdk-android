/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.orgjson

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(json = true, name = "OrgJsonEnvelope", constructorVisibility = ConstructorVisibility.PUBLIC)
private data class OrgJsonEnvelopeSpec(
    val name: String,
    val optional: String?,
    @AdditionalProperties val extras: Map<String, Any?>
)

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.builder

import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(
    builder = true,
    name = "PublicConstructorRecord",
    constructorVisibility = ConstructorVisibility.PUBLIC
)
private class PublicConstructorRecordSpec(val name: String, val details: Details) {
    class Details(val count: Int)
}

@ModelCodegen(
    builder = true,
    name = "InternalConstructorRecord",
    constructorVisibility = ConstructorVisibility.INTERNAL
)
private class InternalConstructorRecordSpec(val value: String)

internal fun constructInternalRecord(value: String): InternalConstructorRecord = InternalConstructorRecord(value)

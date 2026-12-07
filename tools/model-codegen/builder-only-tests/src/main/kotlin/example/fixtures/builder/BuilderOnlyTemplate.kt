/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.builder

import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(builder = true)
private class BuilderOnlyTemplate(
    /** The name displayed to the customer. */
    val displayName: String,
    /** Whether the operation is enabled. */
    val enabled: Boolean,
    val note: String?,
    val details: Details
) {
    class Details(
        /** Labels attached to this operation. */
        val tags: List<String>,
        val count: Int
    )
}

@ModelCodegen(builder = true)
private class OptionalBuilderTemplate(val note: String?)

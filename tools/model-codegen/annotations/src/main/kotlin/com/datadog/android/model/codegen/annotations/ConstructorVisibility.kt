/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.annotations

/** Access allowed to a generated model's primary constructor. */
enum class ConstructorVisibility {
    /** Construction goes through the generated builder or nested JSON adapter. */
    PRIVATE,

    /** Code in the same Kotlin module can also call the constructor directly. */
    INTERNAL,

    /** Consumers in other modules can also call the constructor directly. */
    PUBLIC
}

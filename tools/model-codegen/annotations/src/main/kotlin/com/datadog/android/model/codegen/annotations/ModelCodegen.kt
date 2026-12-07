/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.annotations

/**
 * Selects JSON adapter generation, a separate model with a builder, or both. Enable at least one option.
 * Unannotated nested models inherit the generation flags and constructor visibility.
 *
 * @param json Generates an internal Gson tree adapter. Used alone, it describes the existing class.
 * @param builder Generates a separate model and fluent builder from this class.
 * @param name Names the generated model; empty appends `Impl` to the source root name.
 * @param constructorVisibility Controls generated primary constructors; existing constructors are unchanged.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class ModelCodegen(
    val json: Boolean = false,
    val builder: Boolean = false,
    val name: String = "",
    val constructorVisibility: ConstructorVisibility = ConstructorVisibility.PRIVATE
)

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.annotations

/**
 * Generates an external Gson tree adapter for this existing class without generating another model.
 * The class, its enclosing classes, its primary constructor and serialized getters must be internal or public.
 * Referenced source classes receive external adapters as needed, preserving their original Kotlin types.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class JsonAdapter

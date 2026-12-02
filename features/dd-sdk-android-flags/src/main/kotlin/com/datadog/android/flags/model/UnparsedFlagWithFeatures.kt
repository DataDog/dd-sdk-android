/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.model

import com.datadog.android.lint.InternalApi

/** The normalized features of the selected split, including their original destinations. */
@InternalApi
interface UnparsedFlagWithFeatures : UnparsedFlag {
    /** First valid feature per key in the evaluated split, in wire order. */
    val features: List<FlagSnapshotFeature>
}

/**
 * A feature transported with a snapshot assignment.
 * @property key Unique within the selected split.
 * @property value The feature value in its original wire type.
 * @property destinations Case-sensitive routes, including unknown destinations to preserve during replay.
 */
@InternalApi
class FlagSnapshotFeature(
    val key: String,
    val value: Value,
    val destinations: List<String>
) {
    /** Scalar values retain their wire type when passed through a cross-platform bridge. */
    sealed class Value(internal val scalar: Any) {
        final override fun equals(other: Any?): Boolean = other is Value && scalar == other.scalar

        final override fun hashCode(): Int = scalar.hashCode()

        /** @property text Literal string, including numeric-looking text. */
        class Text(val text: String) : Value(text) {
            override fun toString(): String = "Text(text=$text)"
        }

        /** @property boolean The original boolean, including false. */
        class Bool(val boolean: Boolean) : Value(boolean) {
            override fun toString(): String = "Bool(boolean=$boolean)"
        }

        /** @property number The numeric value. Event routes accept finite doubles. */
        class Numeric(val number: Double) : Value(number) {
            override fun toString(): String = "Numeric(number=$number)"
        }
    }

    constructor(key: String, value: String, destinations: List<String>) : this(key, Value.Text(value), destinations)
    constructor(key: String, value: Boolean, destinations: List<String>) : this(key, Value.Bool(value), destinations)
    constructor(key: String, value: Double, destinations: List<String>) : this(key, Value.Numeric(value), destinations)

    override fun equals(other: Any?): Boolean =
        other is FlagSnapshotFeature && key == other.key && value == other.value && destinations == other.destinations

    override fun hashCode(): Int = 31 * (31 * key.hashCode() + value.hashCode()) + destinations.hashCode()

    override fun toString(): String = "FlagSnapshotFeature(key=$key, value=$value, destinations=$destinations)"
}

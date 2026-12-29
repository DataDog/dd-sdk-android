/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/** `AttributeReference`: the targeting key, or a path into the evaluation context. */
internal data class UfcAttributeReference(val kind: Kind?) {
    sealed interface Kind {
        object TargetingKey : Kind
        data class AttributePath(val path: UfcAttributePath) : Kind
    }

    internal companion object {
        private const val TARGETING_KEY = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val ATTRIBUTE_PATH = (2 shl FIELD_SHIFT) or WIRE_LEN

        fun decode(reader: UfcReader): UfcAttributeReference {
            var kind: Kind? = null
            // While `attribute_path` is the current case, its occurrences merge into one builder (see `UfcBuilder`),
            // and `kind` is null until the end.
            var path: UfcAttributePath.Builder? = null
            reader.forEachField { tag ->
                // The same oneof case again is merged into the previous value; another case replaces it.
                when (tag) {
                    TARGETING_KEY -> {
                        kind = reader.message { UfcEmpty.decode(it) }.let { Kind.TargetingKey }
                        path = null
                    }
                    ATTRIBUTE_PATH -> {
                        val builder = path ?: UfcAttributePath.Builder().also { path = it }
                        kind = null
                        reader.message { builder.merge(it) }
                    }
                    else -> reader.skipField(tag)
                }
            }
            return UfcAttributeReference(path?.let { Kind.AttributePath(it.build()) } ?: kind)
        }
    }
}

/** `AttributePath`. */
internal data class UfcAttributePath(val segments: List<UfcAttributePathSegment>) {
    internal companion object {
        private const val SEGMENTS = (1 shl FIELD_SHIFT) or WIRE_LEN
    }

    /** Merges the occurrences of an `AttributePath` field (see [UfcBuilder]). It starts from a copy of [base]. */
    internal class Builder(base: UfcAttributePath? = null) : UfcBuilder<UfcAttributePath> {
        private val segments = base?.segments.orEmpty().toMutableList()

        override fun merge(reader: UfcReader) {
            reader.forEachField { tag ->
                when (tag) {
                    SEGMENTS -> segments.add(reader.message { UfcAttributePathSegment.decode(it) })
                    else -> reader.skipField(tag)
                }
            }
        }

        override fun build(): UfcAttributePath = UfcAttributePath(segments.toList())
    }
}

/** `AttributePathSegment`. Both indexes are `uint32` values. */
internal data class UfcAttributePathSegment(val kind: Kind?) {
    sealed interface Kind {
        data class ObjectKeyStringIndex(val index: Int) : Kind
        data class ArrayIndex(val index: Int) : Kind
    }

    internal companion object {
        private const val OBJECT_KEY_STRING_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val ARRAY_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT

        fun decode(reader: UfcReader): UfcAttributePathSegment {
            var kind: Kind? = null
            reader.forEachField { tag ->
                when (tag) {
                    OBJECT_KEY_STRING_INDEX -> kind = Kind.ObjectKeyStringIndex(reader.int32())
                    ARRAY_INDEX -> kind = Kind.ArrayIndex(reader.int32())
                    else -> reader.skipField(tag)
                }
            }
            return UfcAttributePathSegment(kind)
        }
    }
}

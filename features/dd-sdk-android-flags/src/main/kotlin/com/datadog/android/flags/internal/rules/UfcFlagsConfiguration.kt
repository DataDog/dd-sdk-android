/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// Decode-only types for `ufc.proto`. Each type maps the tags of its schema message in its companion object, and
// `decode` reads the fields in any order. Any other tag goes to `UfcReader.skipField`: an unknown field, or a known
// field with another wire type. A message field that appears more than once is merged into the previous value, as
// protobuf requires: later scalars win, repeated fields append and message fields merge again. A message without a
// list decodes each occurrence from the previous value (the `base` argument). A message with a list merges each
// occurrence into one `Builder` instead, so that its list is not copied at each occurrence (see `UfcBuilder`).

/** `FlagsConfiguration`: the body of the client rules endpoint. */
internal data class UfcFlagsConfiguration(
    val createdAt: UfcTimestamp?,
    val environmentName: String,
    val flags: Map<String, UfcFlag>,
    val attributes: List<UfcAttributeReference>,
    val strings: List<String>,
    val regexes: List<String>,
    val versions: List<UfcVersion>,
    val jsonStrings: List<String>,
    val conditions: List<UfcCondition>,
    val observeFullEvaluationData: Boolean,
    val evaluatorParams: UfcEvaluatorParams?,
    val environmentId: String
) {
    internal companion object {
        private const val CREATED_AT = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val ENVIRONMENT_NAME = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val FLAGS = (3 shl FIELD_SHIFT) or WIRE_LEN
        private const val ATTRIBUTES = (4 shl FIELD_SHIFT) or WIRE_LEN
        private const val STRINGS = (5 shl FIELD_SHIFT) or WIRE_LEN
        private const val REGEXES = (6 shl FIELD_SHIFT) or WIRE_LEN
        private const val VERSIONS = (7 shl FIELD_SHIFT) or WIRE_LEN
        private const val JSON_STRINGS = (8 shl FIELD_SHIFT) or WIRE_LEN
        private const val CONDITIONS = (9 shl FIELD_SHIFT) or WIRE_LEN
        private const val OBSERVE_FULL_EVALUATION_DATA = (10 shl FIELD_SHIFT) or WIRE_VARINT
        private const val EVALUATOR_PARAMS = (11 shl FIELD_SHIFT) or WIRE_LEN
        private const val ENVIRONMENT_ID = (12 shl FIELD_SHIFT) or WIRE_LEN

        // The `map<string, Flag>` entry message.
        private const val ENTRY_KEY = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val ENTRY_VALUE = (2 shl FIELD_SHIFT) or WIRE_LEN

        fun decode(reader: UfcReader): UfcFlagsConfiguration {
            var createdAt: UfcTimestamp? = null
            var environmentName = ""
            val flags = mutableMapOf<String, UfcFlag>()
            val attributes = mutableListOf<UfcAttributeReference>()
            val strings = mutableListOf<String>()
            val regexes = mutableListOf<String>()
            val versions = mutableListOf<UfcVersion>()
            val jsonStrings = mutableListOf<String>()
            val conditions = mutableListOf<UfcCondition>()
            var observeFullEvaluationData = false
            var evaluatorParams: UfcEvaluatorParams? = null
            var environmentId = ""
            reader.forEachField { tag ->
                when (tag) {
                    CREATED_AT -> createdAt = reader.message { UfcTimestamp.decode(it, createdAt) }
                    ENVIRONMENT_NAME -> environmentName = reader.string()
                    FLAGS -> decodeFlagEntry(reader, flags)
                    ATTRIBUTES -> attributes.add(reader.message { UfcAttributeReference.decode(it) })
                    STRINGS -> strings.add(reader.string())
                    REGEXES -> regexes.add(reader.string())
                    VERSIONS -> versions.add(reader.message { UfcVersion.decode(it) })
                    JSON_STRINGS -> jsonStrings.add(reader.string())
                    CONDITIONS -> conditions.add(reader.message { UfcCondition.decode(it) })
                    OBSERVE_FULL_EVALUATION_DATA -> observeFullEvaluationData = reader.bool()
                    EVALUATOR_PARAMS ->
                        evaluatorParams =
                            reader.message { UfcEvaluatorParams.decode(it, evaluatorParams) }
                    ENVIRONMENT_ID -> environmentId = reader.string()
                    else -> reader.skipField(tag)
                }
            }
            return UfcFlagsConfiguration(
                createdAt = createdAt,
                environmentName = environmentName,
                flags = flags,
                attributes = attributes,
                strings = strings,
                regexes = regexes,
                versions = versions,
                jsonStrings = jsonStrings,
                conditions = conditions,
                observeFullEvaluationData = observeFullEvaluationData,
                evaluatorParams = evaluatorParams,
                environmentId = environmentId
            )
        }

        /**
         * Returns [body] without its `created_at` field, or null when its fields cannot be read. Every other field keeps
         * its exact bytes, in order. The backend sets a new `created_at` each time it builds the same rules, so the
         * core's configuration ID leaves it out, as the browser's does. This SDK cannot encode a configuration, so it
         * copies the bytes of the other fields.
         */
        fun withoutCreatedAt(body: ByteArray): ByteArray? {
            val reader = UfcReader(body)
            val copy = ByteArray(body.size)
            var size = 0
            var start = 0
            reader.forEachField { tag ->
                reader.skipField(tag)
                val end = reader.input.position
                if (tag != CREATED_AT) {
                    for (index in start until end) copy[size++] = body[index]
                }
                start = end
            }
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: size is never negative.
            val result = copy.copyOf(size)
            return if (reader.isMalformed) null else result
        }

        /**
         * Reads one map entry. A missing key is `""`, a missing value is an empty flag, and a later key wins. A value
         * that appears more than once in the entry merges into one builder.
         */
        private fun decodeFlagEntry(reader: UfcReader, flags: MutableMap<String, UfcFlag>) {
            var key = ""
            var value: UfcFlag.Builder? = null
            reader.mapEntry { tag ->
                when (tag) {
                    ENTRY_KEY -> key = reader.string()
                    ENTRY_VALUE -> {
                        val builder = value ?: UfcFlag.Builder().also { value = it }
                        reader.message { builder.merge(it) }
                    }
                    else -> reader.skipField(tag)
                }
            }
            flags[key] = value?.build() ?: UfcFlag.EMPTY
        }
    }
}

/** `google.protobuf.Timestamp`. */
internal data class UfcTimestamp(val seconds: Long, val nanos: Int) {
    internal companion object {
        private const val SECONDS = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val NANOS = (2 shl FIELD_SHIFT) or WIRE_VARINT

        fun decode(reader: UfcReader, base: UfcTimestamp?): UfcTimestamp {
            var seconds = base?.seconds ?: 0L
            var nanos = base?.nanos ?: 0
            reader.forEachField { tag ->
                when (tag) {
                    SECONDS -> seconds = reader.int64()
                    NANOS -> nanos = reader.int32()
                    else -> reader.skipField(tag)
                }
            }
            return UfcTimestamp(seconds, nanos)
        }
    }
}

/** `google.protobuf.Empty` and `TimePartitionKey`. They have no fields, but their bytes must be well-formed. */
internal object UfcEmpty {
    fun decode(reader: UfcReader) {
        reader.forEachField { tag -> reader.skipField(tag) }
    }
}

/** `EvaluatorParams`. [maxDependencyDepth] is a `uint64`, null when the field is absent. */
internal data class UfcEvaluatorParams(val maxDependencyDepth: Long?) {
    internal companion object {
        private const val MAX_DEPENDENCY_DEPTH = (1 shl FIELD_SHIFT) or WIRE_VARINT

        fun decode(reader: UfcReader, base: UfcEvaluatorParams?): UfcEvaluatorParams {
            var maxDependencyDepth = base?.maxDependencyDepth
            reader.forEachField { tag ->
                when (tag) {
                    MAX_DEPENDENCY_DEPTH -> maxDependencyDepth = reader.int64()
                    else -> reader.skipField(tag)
                }
            }
            return UfcEvaluatorParams(maxDependencyDepth)
        }
    }
}

/** `Version`: a semantic version, split into its components. */
internal data class UfcVersion(val components: List<String>, val prerelease: List<String>) {
    internal companion object {
        private const val COMPONENTS = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val PRERELEASE = (2 shl FIELD_SHIFT) or WIRE_LEN

        fun decode(reader: UfcReader): UfcVersion {
            val components = mutableListOf<String>()
            val prerelease = mutableListOf<String>()
            reader.forEachField { tag ->
                when (tag) {
                    COMPONENTS -> components.add(reader.string())
                    PRERELEASE -> prerelease.add(reader.string())
                    else -> reader.skipField(tag)
                }
            }
            return UfcVersion(components, prerelease)
        }
    }
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.EnumValueDescriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Descriptors.FileDescriptor
import com.google.protobuf.DynamicMessage
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.Message
import com.google.protobuf.WireFormat

/**
 * The expected result of [RulesConfigurationDecoder.decode], from protobuf-java and the schema (`ufc-descriptor.binpb`,
 * which `protoc` builds from `ufc.proto`). It is test code only: the SDK has no protobuf dependency.
 *
 * protobuf-java parses the bytes. Then [StrictRules] checks the rules where the SDK decoders are stricter than
 * protobuf-java. They are generic: they read the field types from the schema, not from the decoder.
 */
internal object ProtobufJavaReference {

    sealed interface Verdict {
        data class Accepted(val configuration: UfcFlagsConfiguration) : Verdict
        data class Rejected(val rule: String) : Verdict
    }

    /** `FlagsConfiguration`. */
    val schema: Descriptor = loadSchema()

    fun decode(bytes: ByteArray): Verdict {
        val message = try {
            DynamicMessage.parseFrom(schema, bytes)
        } catch (e: InvalidProtocolBufferException) {
            return Verdict.Rejected(PROTOBUF_JAVA)
        }
        return StrictRules.check(schema, bytes)?.let { Verdict.Rejected(it) }
            ?: Verdict.Accepted(UfcMapper.configuration(message))
    }

    /** Calls [onTag] with the offset of each one-byte tag of [bytes], at every depth. [bytes] must be valid. */
    fun forEachTagOffset(bytes: ByteArray, onTag: (offset: Int) -> Unit) {
        StrictRules.walk(schema, CodedInputStream.newInstance(bytes), bytes.size, onTag)
    }

    private fun loadSchema(): Descriptor {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(SCHEMA)) { "Missing $SCHEMA" }
            .use { it.readBytes() }
        val files = mutableMapOf<String, FileDescriptor>()
        // `protoc --include_imports` writes each file after its dependencies.
        for (file in FileDescriptorSet.parseFrom(bytes).fileList) {
            val dependencies = file.dependencyList.map { files.getValue(it) }.toTypedArray()
            files[file.name] = FileDescriptor.buildFrom(file, dependencies)
        }
        return files.getValue("ufc.proto").findMessageTypeByName("FlagsConfiguration")
    }

    /**
     * The rules where the SDK decoders are stricter than protobuf-java:
     * - [WIRE_TYPE_MISMATCH]: a known field with another wire type than the one of its schema type. protobuf-java
     *   skips it like an unknown field. A packable repeated field accepts the packed and the unpacked encoding.
     * - [GROUP]: the wire types 3 and 4. protobuf-java skips an unknown group, but proto3 has no groups.
     * - [LONG_TAG]: a tag varint above 32 bits. protobuf-java keeps the low 32 bits.
     * - [LONG_LENGTH]: a length varint above 32 bits. protobuf-java keeps the low 32 bits.
     */
    private object StrictRules {

        fun check(schema: Descriptor, bytes: ByteArray): String? {
            return try {
                walk(schema, CodedInputStream.newInstance(bytes), bytes.size) {}
                null
            } catch (e: BrokenRule) {
                e.rule
            } catch (e: InvalidProtocolBufferException) {
                // protobuf-java accepted the same bytes, so this cannot happen.
                throw IllegalStateException("The strict rules read the bytes in another way than protobuf-java", e)
            }
        }

        fun walk(descriptor: Descriptor, input: CodedInputStream, length: Int, onTag: (offset: Int) -> Unit) {
            val outerLimit = input.pushLimit(length)
            while (!input.isAtEnd) {
                val offset = input.totalBytesRead
                val tag = input.readRawVarint64()
                if (input.totalBytesRead == offset + 1) onTag(offset)
                if (tag ushr Int.SIZE_BITS != 0L) throw BrokenRule(LONG_TAG)
                val wireType = tag.toInt() and WIRE_TYPE_MASK
                if (wireType == WireFormat.WIRETYPE_START_GROUP || wireType == WireFormat.WIRETYPE_END_GROUP) {
                    throw BrokenRule(GROUP)
                }
                val field = descriptor.findFieldByNumber((tag ushr FIELD_SHIFT).toInt())
                when {
                    field == null -> skipValue(input, wireType)
                    wireType == field.liteType.wireType -> readValue(field, input, onTag)
                    field.isPackable && wireType == WireFormat.WIRETYPE_LENGTH_DELIMITED -> readPacked(field, input)
                    else -> throw BrokenRule(WIRE_TYPE_MISMATCH)
                }
            }
            input.popLimit(outerLimit)
        }

        private fun readValue(field: FieldDescriptor, input: CodedInputStream, onTag: (offset: Int) -> Unit) {
            if (field.javaType == FieldDescriptor.JavaType.MESSAGE) {
                walk(field.messageType, input, readLength(input), onTag)
            } else {
                skipValue(input, field.liteType.wireType)
            }
        }

        private fun readPacked(field: FieldDescriptor, input: CodedInputStream) {
            val outerLimit = input.pushLimit(readLength(input))
            while (!input.isAtEnd) {
                skipValue(input, field.liteType.wireType)
            }
            input.popLimit(outerLimit)
        }

        private fun skipValue(input: CodedInputStream, wireType: Int) {
            when (wireType) {
                WireFormat.WIRETYPE_VARINT -> input.readRawVarint64()
                WireFormat.WIRETYPE_FIXED64 -> input.skipRawBytes(Long.SIZE_BYTES)
                WireFormat.WIRETYPE_LENGTH_DELIMITED -> input.skipRawBytes(readLength(input))
                WireFormat.WIRETYPE_FIXED32 -> input.skipRawBytes(Int.SIZE_BYTES)
                // `walk` rejects the groups first, and protobuf-java rejects the wire types 6 and 7.
                else -> error("Unexpected wire type $wireType")
            }
        }

        private fun readLength(input: CodedInputStream): Int {
            val length = input.readRawVarint64()
            if (length ushr Int.SIZE_BITS != 0L) throw BrokenRule(LONG_LENGTH)
            return length.toInt()
        }

        private class BrokenRule(val rule: String) : RuntimeException(rule)

        private const val WIRE_TYPE_MASK = 0x07
    }

    /** Maps a `FlagsConfiguration` of protobuf-java to the decoder's types, field by field, with the schema names. */
    private object UfcMapper {

        fun configuration(message: Message): UfcFlagsConfiguration {
            return UfcFlagsConfiguration(
                createdAt = message.optionalMessage("created_at")?.let(::timestamp),
                environmentName = message.value("environment_name"),
                // A later entry with the same key replaces the earlier one.
                flags = message.messages("flags").associate { it.value<String>("key") to flag(it.message("value")) },
                attributes = message.messages("attributes").map(::attributeReference),
                strings = message.list("strings"),
                regexes = message.list("regexes"),
                versions = message.messages("versions").map {
                    UfcVersion(it.list("components"), it.list("prerelease"))
                },
                jsonStrings = message.list("json_strings"),
                conditions = message.messages("conditions").map(::condition),
                observeFullEvaluationData = message.value("observe_full_evaluation_data"),
                evaluatorParams = message.optionalMessage("evaluator_params")?.let {
                    UfcEvaluatorParams(it.optionalValue("max_dependency_depth"))
                },
                environmentId = message.value("environment_id")
            )
        }

        private fun timestamp(message: Message) = UfcTimestamp(message.value("seconds"), message.value("nanos"))

        private fun flag(message: Message): UfcFlag {
            return UfcFlag(
                minimumFeatureLevel = message.value("minimum_feature_level"),
                variationType = UfcVariationType(message.enumNumber("variation_type")),
                variations = message.messages("variations").map(::variation),
                allocations = message.messages("allocations").map(::allocation)
            )
        }

        private fun variation(message: Message): UfcVariation {
            val value = when (message.oneofCase("value")) {
                null -> null
                "string_value_index" -> UfcVariation.Value.StringValueIndex(message.value("string_value_index"))
                "integer_value" -> UfcVariation.Value.IntegerValue(message.value("integer_value"))
                "numeric_value" -> UfcVariation.Value.NumericValue(message.value("numeric_value"))
                "boolean_value" -> UfcVariation.Value.BooleanValue(message.value("boolean_value"))
                "json_string_index" -> UfcVariation.Value.JsonStringIndex(message.value("json_string_index"))
                else -> error("Unexpected oneof case")
            }
            return UfcVariation(message.value("key_string_index"), value)
        }

        private fun allocation(message: Message): UfcAllocation {
            return UfcAllocation(
                key = message.value("key"),
                targetingConditionIndex = message.optionalValue("targeting_condition_index"),
                partitionKey = message.messages("partition_key").map(::partitionKey),
                splits = message.messages("splits").map(::split),
                logExposureEvent = message.value("log_exposure_event"),
                randomizationActivatedAt = message.optionalMessage("randomization_activated_at")?.let(::timestamp)
            )
        }

        private fun partitionKey(message: Message): UfcPartitionKey {
            val kind = when (message.oneofCase("kind")) {
                null -> null
                "time" -> UfcPartitionKey.Kind.Time
                "shard_md5" -> message.message("shard_md5").let {
                    UfcPartitionKey.Kind.ShardMd5(
                        UfcMd5ShardPartitionKey(it.value("salt"), it.value("attribute_index"), it.value("total_shards"))
                    )
                }
                else -> error("Unexpected oneof case")
            }
            return UfcPartitionKey(kind)
        }

        private fun split(message: Message): UfcSplit {
            return UfcSplit(
                ranges = message.messages("ranges").map {
                    UfcPartitionRange(it.optionalValue("from"), it.optionalValue("to"))
                },
                variationIndex = message.value("variation_index"),
                serialId = message.optionalValue("serial_id"),
                reason = UfcReason(message.enumNumber("reason")),
                features = message.messages("features").map(::feature)
            )
        }

        private fun feature(message: Message): UfcFeature {
            val value = when (message.oneofCase("value")) {
                null -> null
                "string_value" -> UfcFeature.Value.StringValue(message.value("string_value"))
                "number_value" -> UfcFeature.Value.NumberValue(message.value("number_value"))
                "bool_value" -> UfcFeature.Value.BoolValue(message.value("bool_value"))
                else -> error("Unexpected oneof case")
            }
            return UfcFeature(message.value("key"), value, message.list("destinations"))
        }

        private fun attributeReference(message: Message): UfcAttributeReference {
            val kind = when (message.oneofCase("kind")) {
                null -> null
                "targeting_key" -> UfcAttributeReference.Kind.TargetingKey
                "attribute_path" -> UfcAttributeReference.Kind.AttributePath(
                    UfcAttributePath(message.message("attribute_path").messages("segments").map(::pathSegment))
                )
                else -> error("Unexpected oneof case")
            }
            return UfcAttributeReference(kind)
        }

        private fun pathSegment(message: Message): UfcAttributePathSegment {
            val kind = when (message.oneofCase("kind")) {
                null -> null
                "object_key_string_index" ->
                    UfcAttributePathSegment.Kind.ObjectKeyStringIndex(message.value("object_key_string_index"))
                "array_index" -> UfcAttributePathSegment.Kind.ArrayIndex(message.value("array_index"))
                else -> error("Unexpected oneof case")
            }
            return UfcAttributePathSegment(kind)
        }

        @Suppress("CyclomaticComplexMethod")
        private fun condition(message: Message): UfcCondition {
            val case = message.oneofCase("kind") ?: return UfcCondition(null)
            val value = message.message(case)
            val kind = when (case) {
                "all" -> UfcCondition.Kind.AllOf(UfcConditionOperands(value.list("condition_indexes")))
                "any" -> UfcCondition.Kind.AnyOf(UfcConditionOperands(value.list("condition_indexes")))
                "numeric" -> UfcCondition.Kind.Numeric(
                    UfcNumericCondition(
                        value.value("attribute_index"),
                        UfcNumericComparator(value.enumNumber("comparator")),
                        value.value("comparand")
                    )
                )
                "regex" -> UfcCondition.Kind.Regex(
                    UfcRegexCondition(value.value("attribute_index"), value.value("regex_index"), value.value("negate"))
                )
                "string_membership" -> UfcCondition.Kind.StringMembership(
                    UfcStringMembershipCondition(
                        value.value("attribute_index"),
                        value.list("string_indexes"),
                        value.value("negate")
                    )
                )
                "sha256_membership" -> UfcCondition.Kind.Sha256Membership(
                    UfcSha256MembershipCondition(
                        value.value("attribute_index"),
                        value.bytes("salt"),
                        value.list<ByteString>("sha256").map { it.toByteArray() },
                        value.value("negate")
                    )
                )
                "attribute_presence" -> UfcCondition.Kind.AttributePresence(
                    UfcAttributePresenceCondition(value.value("attribute_index"), value.value("expect_null"))
                )
                "version" -> UfcCondition.Kind.Version(
                    UfcVersionCondition(
                        value.value("attribute_index"),
                        UfcVersionComparator(value.enumNumber("comparator")),
                        value.value("version_index")
                    )
                )
                "string_comparison" -> UfcCondition.Kind.StringComparison(
                    UfcStringComparisonCondition(
                        value.value("attribute_index"),
                        UfcStringComparator(value.enumNumber("comparator")),
                        value.value("string_index"),
                        value.value("negate")
                    )
                )
                "sha256_string_comparison" -> UfcCondition.Kind.Sha256StringComparison(
                    UfcSha256StringComparisonCondition(
                        value.value("attribute_index"),
                        value.bytes("salt"),
                        UfcSha256StringComparator(value.enumNumber("comparator")),
                        value.value("length"),
                        value.bytes("sha256"),
                        value.value("negate")
                    )
                )
                "flag_evaluation_string_membership" -> UfcCondition.Kind.FlagEvaluationStringMembership(
                    UfcFlagEvaluationStringMembershipCondition(
                        value.value("flag_key_string_index"),
                        value.list("variant_key_string_indexes"),
                        value.value("negate")
                    )
                )
                else -> error("Unexpected oneof case")
            }
            return UfcCondition(kind)
        }

        private fun Message.field(name: String): FieldDescriptor {
            return checkNotNull(descriptorForType.findFieldByName(name)) { "No field $name" }
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T> Message.value(name: String): T = getField(field(name)) as T

        private fun <T> Message.optionalValue(name: String): T? = if (hasField(field(name))) value(name) else null

        private fun Message.message(name: String): Message = value(name)

        private fun Message.optionalMessage(name: String): Message? = optionalValue(name)

        private fun <T> Message.list(name: String): List<T> = value(name)

        private fun Message.messages(name: String): List<Message> = list(name)

        private fun Message.bytes(name: String): ByteArray = value<ByteString>(name).toByteArray()

        private fun Message.enumNumber(name: String): Int = value<EnumValueDescriptor>(name).number

        private fun Message.oneofCase(name: String): String? {
            val oneof = descriptorForType.oneofs.first { it.name == name }
            return getOneofFieldDescriptor(oneof)?.name
        }
    }

    const val PROTOBUF_JAVA = "rejected by protobuf-java"
    const val WIRE_TYPE_MISMATCH = "known field with another wire type"
    const val GROUP = "group wire type"
    const val LONG_TAG = "tag above 32 bits"
    const val LONG_LENGTH = "length above 32 bits"

    private const val SCHEMA = "rules/ufc-descriptor.binpb"
}

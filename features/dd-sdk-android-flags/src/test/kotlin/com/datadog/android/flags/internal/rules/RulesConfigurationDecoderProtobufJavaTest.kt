/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.ProtobufJavaReference.Verdict
import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.DynamicMessage
import com.google.protobuf.Message
import com.google.protobuf.UnknownFieldSet
import com.google.protobuf.WireFormat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.Random

/**
 * Compares [RulesConfigurationDecoder] with protobuf-java (see [ProtobufJavaReference]) on a corpus of valid and
 * corrupted inputs. The decoder must accept and reject the same inputs, and decode the same values.
 *
 * The corpus is the same on every run: the random corruption uses a fixed seed.
 */
internal class RulesConfigurationDecoderProtobufJavaTest {

    @Test
    fun `M accept and reject the same inputs as the reference W decode() {corpus}`() {
        // When
        val disagreements = results.filter { (it.decoded != null) != (it.expected is Verdict.Accepted) }

        // Then
        assertThat(disagreements.take(MAX_REPORTED).map { it.describe() })
            .describedAs("${disagreements.size} disagreements in ${results.size} inputs")
            .isEmpty()
    }

    @Test
    fun `M decode the same values as protobuf-java W decode() {accepted inputs of the corpus}`() {
        // When
        val differences = results.filter { result ->
            val expected = result.expected as? Verdict.Accepted
            result.decoded != null && expected != null && !sameValues(result.decoded, expected.configuration)
        }

        // Then
        assertThat(differences.take(MAX_REPORTED).map { it.describe() })
            .describedAs("${differences.size} value differences in ${results.size} inputs")
            .isEmpty()
    }

    @Test
    fun `M decode the merge cases like protobuf-java W decode() {valid seeds}`() {
        // When
        val verdicts = mergeSeeds().map { ProtobufJavaReference.decode(it) to RulesConfigurationDecoder.decode(it) }

        // Then
        verdicts.forEach { (expected, decoded) ->
            val configuration = checkNotNull((expected as? Verdict.Accepted)?.configuration) { "Expected $expected" }
            assertThat(sameValues(checkNotNull(decoded), configuration)).describedAs("$decoded").isTrue()
        }
    }

    @Test
    fun `M reach every verdict W build the corpus`() {
        // When
        val verdicts = results.groupingBy { (it.expected as? Verdict.Rejected)?.rule ?: ACCEPTED }.eachCount()

        // Then
        // Each verdict needs inputs, or the comparison does not check that rule.
        assertThat(verdicts.keys).containsExactlyInAnyOrder(
            ACCEPTED,
            ProtobufJavaReference.PROTOBUF_JAVA,
            ProtobufJavaReference.LONG_TAG,
            ProtobufJavaReference.LONG_HEADER,
            ProtobufJavaReference.LONG_LENGTH,
            ProtobufJavaReference.TOO_DEEP
        )
        assertThat(verdicts.values).allMatch { it >= MIN_INPUTS_PER_VERDICT }
    }

    private class Result(val bytes: ByteArray, val decoded: UfcFlagsConfiguration?, val expected: Verdict) {
        fun describe(): String {
            val hex = bytes.joinToString("") { "%02x".format(Locale.US, it) }
            return "decoded=${decoded != null} expected=$expected bytes=$hex"
        }
    }

    companion object {
        private const val ACCEPTED = "accepted"
        private const val RANDOM_SEED = 4254L
        private const val RANDOM_INPUTS = 20_000
        private const val MIN_INPUTS_PER_VERDICT = 10
        private const val MAX_REPORTED = 5

        // A field number that `ufc.proto` does not use in any message.
        private const val UNKNOWN_FIELD = 15

        private val results: List<Result> by lazy {
            buildCorpus().map { Result(it, RulesConfigurationDecoder.decode(it), ProtobufJavaReference.decode(it)) }
        }

        // region Corpus

        private fun buildCorpus(): List<ByteArray> {
            val seeds = listOf(
                readFixture("rules/all-fields.binpb"),
                readFixture("browser-rules/browser-rules.binpb"),
                readFixture("rules/merge-update.binpb"),
                readFixture("rules/all-fields.binpb") + readFixture("rules/merge-update.binpb")
            ) + mergeSeeds()
            val corpus = DecodingCases.all.map { it.bytes }.toMutableList()
            seeds.forEach { seed ->
                corpus += seed
                corpus += wireTypeSubstitutions(seed)
                corpus += truncations(seed)
                corpus += topLevelVarintVariants(seed)
                corpus += topLevelInsertions(seed)
                corpus += nestedInsertions(seed)
            }
            val random = Random(RANDOM_SEED)
            repeat(RANDOM_INPUTS) { corpus += randomCorruption(random, seeds) }
            return corpus
        }

        /** Each one-byte tag, at every depth, with each other wire type (0 to 7). */
        private fun wireTypeSubstitutions(seed: ByteArray): List<ByteArray> {
            val variants = mutableListOf<ByteArray>()
            ProtobufJavaReference.forEachTagOffset(seed) { offset ->
                val tag = seed[offset].toInt()
                for (wireType in 0..WIRE_TYPE_MAX) {
                    if (wireType != tag and WIRE_TYPE_MASK) {
                        variants +=
                            seed.copyOf().also { it[offset] = ((tag and WIRE_TYPE_MASK.inv()) or wireType).toByte() }
                    }
                }
            }
            return variants
        }

        private fun truncations(seed: ByteArray): List<ByteArray> = (0 until seed.size).map { seed.copyOf(it) }

        /**
         * Each top-level tag and length, written as a longer varint: with the same value (protobuf accepts redundant
         * varint bytes), and with a bit above 32 (protobuf-java keeps the low 32 bits, the strict rules reject it).
         * A tag has 5 bytes (the most that SwiftProtobuf reads in a message) or 6 bytes.
         */
        private fun topLevelVarintVariants(seed: ByteArray): List<ByteArray> {
            val variants = mutableListOf<ByteArray>()
            for (field in topLevelFields(seed)) {
                val tag = readVarint(seed, field.start)
                variants += seed.replace(field.start, field.tagEnd, paddedVarint(tag, MAX_SHORT_TAG_SIZE))
                variants += seed.replace(field.start, field.tagEnd, paddedVarint(tag, MAX_SHORT_TAG_SIZE + 1))
                variants += seed.replace(field.start, field.tagEnd, varint(tag or BIT_32))
                if (field.lengthEnd > field.tagEnd) {
                    val length = readVarint(seed, field.tagEnd)
                    variants += seed.replace(field.tagEnd, field.lengthEnd, paddedVarint(length, PADDED_LENGTH_SIZE))
                    variants += seed.replace(field.tagEnd, field.lengthEnd, varint(length or BIT_32))
                    variants += seed.replace(field.tagEnd, field.lengthEnd, varint(length + 1))
                    if (length > 0) variants += seed.replace(field.tagEnd, field.lengthEnd, varint(length - 1))
                }
            }
            return variants
        }

        /**
         * Before each top-level field and at the end: unknown fields, groups, invalid tags, and wrong wire types. With
         * the top-level message, 99 nested groups make 100 levels, the most that SwiftProtobuf accepts.
         */
        private fun topLevelInsertions(seed: ByteArray): List<ByteArray> {
            val insertions = listOf(
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_VARINT, varint(1)),
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_FIXED64, ByteArray(8)),
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_LENGTH_DELIMITED, varint(2) + byteArrayOf(1, 2)),
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_FIXED32, ByteArray(4)),
                // The largest field number.
                field(MAX_FIELD_NUMBER, WireFormat.WIRETYPE_VARINT, varint(1)),
                // A group with a varint inside, a lone end-group tag, and the wire types 6 and 7.
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_START_GROUP, field(1, WireFormat.WIRETYPE_VARINT, varint(1))) +
                    field(UNKNOWN_FIELD, WireFormat.WIRETYPE_END_GROUP, ByteArray(0)),
                field(UNKNOWN_FIELD, WireFormat.WIRETYPE_END_GROUP, ByteArray(0)),
                nestedGroups(MAX_DEPTH - 1).toByteArray(),
                nestedGroups(MAX_DEPTH).toByteArray(),
                field(UNKNOWN_FIELD, 6, ByteArray(4)),
                field(UNKNOWN_FIELD, 7, ByteArray(4)),
                // Field number 0.
                byteArrayOf(0x00, 0x01)
            ) + ProtobufJavaReference.schema.fields.flatMap { wrongWireTypeFields(it) }
            val positions = topLevelFields(seed).map { it.start } + seed.size
            return positions.flatMap { position -> insertions.map { seed.replace(position, position, it) } }
        }

        /**
         * In each embedded message of the seed, at every depth: an extra field with each wrong wire type for each field
         * of the schema message, an unknown field of each wire type, an unknown group, and [DEEP_GROUPS] nested
         * groups, which pass the nesting limit only in the deeper messages. protobuf-java encodes the result, so the
         * lengths of the enclosing messages stay valid.
         */
        private fun nestedInsertions(seed: ByteArray): List<ByteArray> {
            val message = DynamicMessage.parseFrom(ProtobufJavaReference.schema, seed)
            return withExtraFields(message) { descriptor ->
                val unknownFields = listOf(
                    UnknownFieldSet.Field.newBuilder().addVarint(1).build(),
                    UnknownFieldSet.Field.newBuilder().addFixed64(1).build(),
                    UnknownFieldSet.Field.newBuilder().addLengthDelimited(ByteString.EMPTY).build(),
                    UnknownFieldSet.Field.newBuilder().addFixed32(1).build(),
                    UnknownFieldSet.Field.newBuilder().addGroup(UnknownFieldSet.getDefaultInstance()).build()
                ).map { UnknownFieldSet.newBuilder().addField(UNKNOWN_FIELD, it).build() }
                unknownFields + nestedGroups(DEEP_GROUPS) + descriptor.fields.flatMap { field ->
                    wrongWireTypes(field).map { wireType ->
                        UnknownFieldSet.newBuilder().addField(field.number, unknownField(wireType)).build()
                    }
                }
            }.map { it.toByteArray() }.drop(1)
        }

        /** [message] with one of [extraFields] added to the unknown fields of one of its messages, at every depth. */
        private fun withExtraFields(
            message: Message,
            extraFields: (Descriptor) -> List<UnknownFieldSet>
        ): List<Message> {
            val variants = mutableListOf(message)
            for (extra in extraFields(message.descriptorForType)) {
                variants += message.toBuilder()
                    .setUnknownFields(UnknownFieldSet.newBuilder(message.unknownFields).mergeFrom(extra).build())
                    .build()
            }
            for ((field, value) in message.allFields) {
                if (field.javaType != FieldDescriptor.JavaType.MESSAGE) continue
                if (field.isRepeated) {
                    (value as List<*>).forEachIndexed { index, child ->
                        withExtraFields(child as Message, extraFields).drop(1).forEach {
                            variants += message.toBuilder().setRepeatedField(field, index, it).build()
                        }
                    }
                } else {
                    withExtraFields(value as Message, extraFields).drop(1).forEach {
                        variants += message.toBuilder().setField(field, it).build()
                    }
                }
            }
            return variants
        }

        @Suppress("MagicNumber")
        private fun randomCorruption(random: Random, seeds: List<ByteArray>): ByteArray {
            var bytes = seeds[random.nextInt(seeds.size)].copyOf()
            when (random.nextInt(5)) {
                0 -> repeat(1 + random.nextInt(4)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
                1 -> {
                    val index = random.nextInt(bytes.size)
                    bytes[index] = (bytes[index].toInt() xor (1 shl random.nextInt(8))).toByte()
                }
                2 -> {
                    val index = random.nextInt(bytes.size + 1)
                    bytes = bytes.replace(index, index, byteArrayOf(random.nextInt(256).toByte()))
                }
                3 -> {
                    val index = random.nextInt(bytes.size)
                    bytes = bytes.replace(index, index + 1, ByteArray(0))
                }
                else -> {
                    val other = seeds[random.nextInt(seeds.size)]
                    bytes = bytes.copyOf(random.nextInt(bytes.size + 1)) +
                        other.copyOfRange(random.nextInt(other.size + 1), other.size)
                }
            }
            return if (random.nextInt(4) == 0) bytes.copyOf(random.nextInt(bytes.size + 1)) else bytes
        }

        /** Valid configurations that repeat messages and oneof cases, so that the decoders must merge them. */
        fun mergeSeeds(): List<ByteArray> {
            val numericAttribute = messageField(CONDITION_NUMERIC, field(1, WireFormat.WIRETYPE_VARINT, varint(1)))
            val numericComparand = messageField(CONDITION_NUMERIC, field(3, WireFormat.WIRETYPE_FIXED64, double(2.5)))
            val regex = messageField(CONDITION_REGEX, field(2, WireFormat.WIRETYPE_VARINT, varint(3)))
            val membership = messageField(
                CONDITION_STRING_MEMBERSHIP,
                field(2, WireFormat.WIRETYPE_VARINT, varint(4)),
                field(2, WireFormat.WIRETYPE_LENGTH_DELIMITED, varint(2) + varint(5) + varint(6)),
                field(2, WireFormat.WIRETYPE_VARINT, varint(7))
            )
            val shard = { number: Int, value: ByteArray ->
                messageField(2, field(number, WireFormat.WIRETYPE_VARINT, value))
            }
            val time = messageField(1)
            val allocation = messageField(
                FLAG_ALLOCATIONS,
                messageField(ALLOCATION_PARTITION_KEY, shard(2, varint(1)), time, shard(3, varint(9))),
                messageField(ALLOCATION_PARTITION_KEY, shard(2, varint(1)), shard(3, varint(9))),
                messageField(ALLOCATION_RANDOMIZATION_ACTIVATED_AT, field(1, WireFormat.WIRETYPE_VARINT, varint(5))),
                messageField(ALLOCATION_RANDOMIZATION_ACTIVATED_AT, field(2, WireFormat.WIRETYPE_VARINT, varint(6)))
            )
            val segment = { number: Int -> messageField(1, field(number, WireFormat.WIRETYPE_VARINT, varint(1))) }
            val path = { number: Int -> messageField(2, segment(number)) }
            return listOf(
                // A oneof case, another case, then the first case again: the last one starts from an empty value.
                messageField(CONFIGURATION_CONDITIONS, numericAttribute, regex, numericComparand),
                messageField(CONFIGURATION_CONDITIONS, numericAttribute, numericComparand),
                messageField(CONFIGURATION_CONDITIONS, membership),
                messageField(CONFIGURATION_ATTRIBUTES, path(1), messageField(1), path(2)),
                messageField(CONFIGURATION_ATTRIBUTES, path(1), path(2)),
                // A map entry with its value twice, then another entry with the same key.
                messageField(
                    CONFIGURATION_FLAGS,
                    stringField(1, "flag"),
                    messageField(2, field(1, WireFormat.WIRETYPE_VARINT, varint(3))),
                    messageField(2, allocation)
                ),
                messageField(CONFIGURATION_FLAGS, stringField(1, "flag"), messageField(2, allocation)) +
                    messageField(CONFIGURATION_FLAGS, stringField(1, "flag"), messageField(2, field(2, 0, varint(4)))),
                messageField(CONFIGURATION_EVALUATOR_PARAMS, field(1, WireFormat.WIRETYPE_VARINT, varint(3))) +
                    messageField(CONFIGURATION_EVALUATOR_PARAMS)
            )
        }

        // endregion

        // region Comparison

        /** Compares the values. The SHA-256 conditions are not data classes, so their byte arrays are compared here. */
        private fun sameValues(actual: UfcFlagsConfiguration, expected: UfcFlagsConfiguration): Boolean {
            return actual.copy(conditions = emptyList()) == expected.copy(conditions = emptyList()) &&
                actual.conditions.map(::comparable) == expected.conditions.map(::comparable)
        }

        private fun comparable(condition: UfcCondition): Any? {
            return when (val kind = condition.kind) {
                is UfcCondition.Kind.Sha256Membership -> kind.condition.let {
                    listOf(it.attributeIndex, it.salt.toList(), it.sha256.map(ByteArray::toList), it.negate)
                }
                is UfcCondition.Kind.Sha256StringComparison -> kind.condition.let {
                    listOf(it.attributeIndex, it.salt.toList(), it.comparator, it.length, it.sha256.toList(), it.negate)
                }
                is UfcCondition.Kind.AllOf,
                is UfcCondition.Kind.AnyOf,
                is UfcCondition.Kind.Numeric,
                is UfcCondition.Kind.Regex,
                is UfcCondition.Kind.StringMembership,
                is UfcCondition.Kind.AttributePresence,
                is UfcCondition.Kind.Version,
                is UfcCondition.Kind.StringComparison,
                is UfcCondition.Kind.FlagEvaluationStringMembership,
                null -> kind
            }
        }

        // endregion

        // region Wire format helpers

        private const val WIRE_TYPE_MASK = 0x07
        private const val WIRE_TYPE_MAX = 7
        private const val MAX_FIELD_NUMBER = (1 shl 29) - 1
        private const val BIT_32 = 1L shl 32
        private const val PADDED_LENGTH_SIZE = 6

        // The longest tag in a message, and the deepest nesting of messages and groups, in SwiftProtobuf.
        private const val MAX_SHORT_TAG_SIZE = 5
        private const val MAX_DEPTH = 100

        // Accepted in the first 3 levels of messages, and too deep from the fourth.
        private const val DEEP_GROUPS = MAX_DEPTH - 3

        private const val CONFIGURATION_FLAGS = 3
        private const val CONFIGURATION_ATTRIBUTES = 4
        private const val CONFIGURATION_CONDITIONS = 9
        private const val CONFIGURATION_EVALUATOR_PARAMS = 11
        private const val FLAG_ALLOCATIONS = 4
        private const val ALLOCATION_PARTITION_KEY = 3
        private const val ALLOCATION_RANDOMIZATION_ACTIVATED_AT = 6
        private const val CONDITION_NUMERIC = 3
        private const val CONDITION_REGEX = 4
        private const val CONDITION_STRING_MEMBERSHIP = 5

        private class TopLevelField(val start: Int, val tagEnd: Int, val lengthEnd: Int)

        private fun topLevelFields(bytes: ByteArray): List<TopLevelField> {
            val input = CodedInputStream.newInstance(bytes)
            val fields = mutableListOf<TopLevelField>()
            while (!input.isAtEnd) {
                val start = input.totalBytesRead
                val tag = input.readTag()
                val tagEnd = input.totalBytesRead
                if (WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_LENGTH_DELIMITED) {
                    val length = input.readRawVarint32()
                    fields += TopLevelField(start, tagEnd, input.totalBytesRead)
                    input.skipRawBytes(length)
                } else {
                    input.skipField(tag)
                    fields += TopLevelField(start, tagEnd, tagEnd)
                }
            }
            return fields
        }

        /** The wire types that the schema type of [field] does not accept. */
        private fun wrongWireTypes(field: FieldDescriptor): List<Int> {
            val accepted = setOfNotNull(
                field.liteType.wireType,
                WireFormat.WIRETYPE_LENGTH_DELIMITED.takeIf { field.isPackable }
            )
            return listOf(
                WireFormat.WIRETYPE_VARINT,
                WireFormat.WIRETYPE_FIXED64,
                WireFormat.WIRETYPE_LENGTH_DELIMITED,
                WireFormat.WIRETYPE_FIXED32
            ) - accepted
        }

        private fun wrongWireTypeFields(field: FieldDescriptor): List<ByteArray> {
            return wrongWireTypes(field).map { wireType ->
                val value = when (wireType) {
                    WireFormat.WIRETYPE_VARINT -> varint(1)
                    WireFormat.WIRETYPE_FIXED64 -> ByteArray(8)
                    WireFormat.WIRETYPE_LENGTH_DELIMITED -> varint(0)
                    else -> ByteArray(4)
                }
                field(field.number, wireType, value)
            }
        }

        private fun unknownField(wireType: Int): UnknownFieldSet.Field {
            val builder = UnknownFieldSet.Field.newBuilder()
            when (wireType) {
                WireFormat.WIRETYPE_VARINT -> builder.addVarint(1)
                WireFormat.WIRETYPE_FIXED64 -> builder.addFixed64(1)
                WireFormat.WIRETYPE_LENGTH_DELIMITED -> builder.addLengthDelimited(ByteString.EMPTY)
                else -> builder.addFixed32(1)
            }
            return builder.build()
        }

        private fun field(number: Int, wireType: Int, value: ByteArray): ByteArray {
            return varint((number.toLong() shl 3) or wireType.toLong()) + value
        }

        private fun messageField(number: Int, vararg fields: ByteArray): ByteArray {
            val value = fields.fold(ByteArray(0)) { all, field -> all + field }
            return field(number, WireFormat.WIRETYPE_LENGTH_DELIMITED, varint(value.size.toLong()) + value)
        }

        private fun stringField(number: Int, value: String): ByteArray = messageField(number, value.toByteArray())

        private fun double(value: Double): ByteArray {
            return ByteBuffer.allocate(Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array()
        }

        private fun varint(value: Long): ByteArray {
            val bytes = mutableListOf<Byte>()
            var rest = value
            while (rest and 0x7FL.inv() != 0L) {
                bytes += ((rest and 0x7F) or 0x80).toByte()
                rest = rest ushr 7
            }
            bytes += rest.toByte()
            return bytes.toByteArray()
        }

        private fun varint(value: Int): ByteArray = varint(value.toLong())

        /** [value] as a varint of [size] bytes: protobuf accepts redundant continuation bytes. */
        private fun paddedVarint(value: Long, size: Int): ByteArray {
            return ByteArray(size) { index ->
                val payload = (value ushr (index * 7)) and 0x7F
                if (index < size - 1) (payload or 0x80).toByte() else payload.toByte()
            }
        }

        /** Groups of [UNKNOWN_FIELD] nested [count] levels deep. */
        private fun nestedGroups(count: Int): UnknownFieldSet {
            var groups = UnknownFieldSet.getDefaultInstance()
            repeat(count) {
                val group = UnknownFieldSet.Field.newBuilder().addGroup(groups).build()
                groups = UnknownFieldSet.newBuilder().addField(UNKNOWN_FIELD, group).build()
            }
            return groups
        }

        private fun readVarint(bytes: ByteArray, offset: Int): Long {
            return CodedInputStream.newInstance(bytes, offset, bytes.size - offset).readRawVarint64()
        }

        private fun ByteArray.replace(start: Int, end: Int, replacement: ByteArray): ByteArray {
            return copyOfRange(0, start) + replacement + copyOfRange(end, size)
        }

        private fun readFixture(name: String): ByteArray {
            val stream = checkNotNull(RulesConfigurationDecoderProtobufJavaTest::class.java.classLoader)
                .getResourceAsStream(name)
            return checkNotNull(stream) { "Missing $name" }.use { it.readBytes() }
        }

        // endregion
    }
}

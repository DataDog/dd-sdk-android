/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// All indexes in conditions are `uint32` values into the configuration's tables (attributes, strings, regexes,
// versions, conditions).

/** `Condition`. A condition refers to other conditions by index, so the types do not nest. */
internal data class UfcCondition(val kind: Kind?) {
    sealed interface Kind {
        data class AllOf(val operands: UfcConditionOperands) : Kind
        data class AnyOf(val operands: UfcConditionOperands) : Kind
        data class Numeric(val condition: UfcNumericCondition) : Kind
        data class Regex(val condition: UfcRegexCondition) : Kind
        data class StringMembership(val condition: UfcStringMembershipCondition) : Kind
        data class Sha256Membership(val condition: UfcSha256MembershipCondition) : Kind
        data class AttributePresence(val condition: UfcAttributePresenceCondition) : Kind
        data class Version(val condition: UfcVersionCondition) : Kind
        data class StringComparison(val condition: UfcStringComparisonCondition) : Kind
        data class Sha256StringComparison(val condition: UfcSha256StringComparisonCondition) : Kind
        data class FlagEvaluationStringMembership(val condition: UfcFlagEvaluationStringMembershipCondition) : Kind
    }

    internal companion object {
        private const val ALL = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val ANY = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val NUMERIC = (3 shl FIELD_SHIFT) or WIRE_LEN
        private const val REGEX = (4 shl FIELD_SHIFT) or WIRE_LEN
        private const val STRING_MEMBERSHIP = (5 shl FIELD_SHIFT) or WIRE_LEN
        private const val SHA256_MEMBERSHIP = (6 shl FIELD_SHIFT) or WIRE_LEN
        private const val ATTRIBUTE_PRESENCE = (7 shl FIELD_SHIFT) or WIRE_LEN
        private const val VERSION = (8 shl FIELD_SHIFT) or WIRE_LEN
        private const val STRING_COMPARISON = (9 shl FIELD_SHIFT) or WIRE_LEN
        private const val SHA256_STRING_COMPARISON = (10 shl FIELD_SHIFT) or WIRE_LEN
        private const val FLAG_EVALUATION_STRING_MEMBERSHIP = (11 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..11

        fun decode(reader: UfcReader): UfcCondition {
            var kind: Kind? = null
            reader.forEachField { tag ->
                // The same oneof case again is merged into the previous value; another case replaces it.
                kind = when (tag) {
                    ALL -> Kind.AllOf(
                        reader.message { UfcConditionOperands.decode(it, (kind as? Kind.AllOf)?.operands) }
                    )
                    ANY -> Kind.AnyOf(
                        reader.message { UfcConditionOperands.decode(it, (kind as? Kind.AnyOf)?.operands) }
                    )
                    NUMERIC -> Kind.Numeric(
                        reader.message { UfcNumericCondition.decode(it, (kind as? Kind.Numeric)?.condition) }
                    )
                    REGEX -> Kind.Regex(
                        reader.message { UfcRegexCondition.decode(it, (kind as? Kind.Regex)?.condition) }
                    )
                    STRING_MEMBERSHIP -> Kind.StringMembership(
                        reader.message {
                            UfcStringMembershipCondition.decode(it, (kind as? Kind.StringMembership)?.condition)
                        }
                    )
                    SHA256_MEMBERSHIP -> Kind.Sha256Membership(
                        reader.message {
                            UfcSha256MembershipCondition.decode(it, (kind as? Kind.Sha256Membership)?.condition)
                        }
                    )
                    ATTRIBUTE_PRESENCE -> Kind.AttributePresence(
                        reader.message {
                            UfcAttributePresenceCondition.decode(it, (kind as? Kind.AttributePresence)?.condition)
                        }
                    )
                    VERSION -> Kind.Version(
                        reader.message { UfcVersionCondition.decode(it, (kind as? Kind.Version)?.condition) }
                    )
                    STRING_COMPARISON -> Kind.StringComparison(
                        reader.message {
                            UfcStringComparisonCondition.decode(it, (kind as? Kind.StringComparison)?.condition)
                        }
                    )
                    SHA256_STRING_COMPARISON -> Kind.Sha256StringComparison(
                        reader.message {
                            UfcSha256StringComparisonCondition.decode(
                                it,
                                (kind as? Kind.Sha256StringComparison)?.condition
                            )
                        }
                    )
                    FLAG_EVALUATION_STRING_MEMBERSHIP -> Kind.FlagEvaluationStringMembership(
                        reader.message {
                            UfcFlagEvaluationStringMembershipCondition.decode(
                                it,
                                (kind as? Kind.FlagEvaluationStringMembership)?.condition
                            )
                        }
                    )
                    else -> kind.also { reader.skipField(tag, FIELD_NUMBERS) }
                }
            }
            return UfcCondition(kind)
        }
    }
}

/** `ConditionOperands`: the conditions that `all` or `any` combines. */
internal data class UfcConditionOperands(val conditionIndexes: List<Int>) {
    internal companion object {
        private const val CONDITION_INDEXES = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val CONDITION_INDEXES_PACKED = (1 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..1

        fun decode(reader: UfcReader, base: UfcConditionOperands?): UfcConditionOperands {
            val conditionIndexes = base?.conditionIndexes.orEmpty().toMutableList()
            reader.forEachField { tag ->
                when (tag) {
                    CONDITION_INDEXES -> conditionIndexes.add(reader.int32())
                    CONDITION_INDEXES_PACKED -> reader.input.readPackedInt32s(conditionIndexes)
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcConditionOperands(conditionIndexes)
        }
    }
}

/** `FlagEvaluationStringMembershipCondition`: matches the variant of another flag. */
internal data class UfcFlagEvaluationStringMembershipCondition(
    val flagKeyStringIndex: Int,
    val variantKeyStringIndexes: List<Int>,
    val negate: Boolean
) {
    internal companion object {
        private const val FLAG_KEY_STRING_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val VARIANT_KEY_STRING_INDEXES = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val VARIANT_KEY_STRING_INDEXES_PACKED = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val NEGATE = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..3

        fun decode(
            reader: UfcReader,
            base: UfcFlagEvaluationStringMembershipCondition?
        ): UfcFlagEvaluationStringMembershipCondition {
            var flagKeyStringIndex = base?.flagKeyStringIndex ?: 0
            val variantKeyStringIndexes = base?.variantKeyStringIndexes.orEmpty().toMutableList()
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    FLAG_KEY_STRING_INDEX -> flagKeyStringIndex = reader.int32()
                    VARIANT_KEY_STRING_INDEXES -> variantKeyStringIndexes.add(reader.int32())
                    VARIANT_KEY_STRING_INDEXES_PACKED -> reader.input.readPackedInt32s(variantKeyStringIndexes)
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcFlagEvaluationStringMembershipCondition(flagKeyStringIndex, variantKeyStringIndexes, negate)
        }
    }
}

/** `NumericCondition`. */
internal data class UfcNumericCondition(
    val attributeIndex: Int,
    val comparator: UfcNumericComparator,
    val comparand: Double
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val COMPARATOR = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val COMPARAND = (3 shl FIELD_SHIFT) or WIRE_I64
        private val FIELD_NUMBERS = 1..3

        fun decode(reader: UfcReader, base: UfcNumericCondition?): UfcNumericCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var comparator = base?.comparator ?: UfcNumericComparator.UNSPECIFIED
            var comparand = base?.comparand ?: 0.0
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    COMPARATOR -> comparator = UfcNumericComparator(reader.int32())
                    COMPARAND -> comparand = reader.double()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcNumericCondition(attributeIndex, comparator, comparand)
        }
    }
}

/** `RegexCondition`. */
internal data class UfcRegexCondition(val attributeIndex: Int, val regexIndex: Int, val negate: Boolean) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val REGEX_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val NEGATE = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..3

        fun decode(reader: UfcReader, base: UfcRegexCondition?): UfcRegexCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var regexIndex = base?.regexIndex ?: 0
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    REGEX_INDEX -> regexIndex = reader.int32()
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcRegexCondition(attributeIndex, regexIndex, negate)
        }
    }
}

/** `StringMembershipCondition`. */
internal data class UfcStringMembershipCondition(
    val attributeIndex: Int,
    val stringIndexes: List<Int>,
    val negate: Boolean
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val STRING_INDEXES = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val STRING_INDEXES_PACKED = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val NEGATE = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..3

        fun decode(reader: UfcReader, base: UfcStringMembershipCondition?): UfcStringMembershipCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            val stringIndexes = base?.stringIndexes.orEmpty().toMutableList()
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    STRING_INDEXES -> stringIndexes.add(reader.int32())
                    STRING_INDEXES_PACKED -> reader.input.readPackedInt32s(stringIndexes)
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcStringMembershipCondition(attributeIndex, stringIndexes, negate)
        }
    }
}

/** `StringComparisonCondition`. */
internal data class UfcStringComparisonCondition(
    val attributeIndex: Int,
    val comparator: UfcStringComparator,
    val stringIndex: Int,
    val negate: Boolean
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val COMPARATOR = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val STRING_INDEX = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private const val NEGATE = (4 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..4

        fun decode(reader: UfcReader, base: UfcStringComparisonCondition?): UfcStringComparisonCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var comparator = base?.comparator ?: UfcStringComparator.UNSPECIFIED
            var stringIndex = base?.stringIndex ?: 0
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    COMPARATOR -> comparator = UfcStringComparator(reader.int32())
                    STRING_INDEX -> stringIndex = reader.int32()
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcStringComparisonCondition(attributeIndex, comparator, stringIndex, negate)
        }
    }
}

/**
 * `Sha256StringComparisonCondition`: compares a SHA-256 digest of a part of the attribute. Not a data class, because
 * its byte arrays have no value equality.
 */
internal class UfcSha256StringComparisonCondition(
    val attributeIndex: Int,
    val salt: ByteArray,
    val comparator: UfcSha256StringComparator,
    val length: Int,
    val sha256: ByteArray,
    val negate: Boolean
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val SALT = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val COMPARATOR = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private const val LENGTH = (4 shl FIELD_SHIFT) or WIRE_VARINT
        private const val SHA256 = (5 shl FIELD_SHIFT) or WIRE_LEN
        private const val NEGATE = (6 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..6

        fun decode(reader: UfcReader, base: UfcSha256StringComparisonCondition?): UfcSha256StringComparisonCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var salt = base?.salt ?: ByteArray(0)
            var comparator = base?.comparator ?: UfcSha256StringComparator.UNSPECIFIED
            var length = base?.length ?: 0
            var sha256 = base?.sha256 ?: ByteArray(0)
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    SALT -> salt = reader.bytes()
                    COMPARATOR -> comparator = UfcSha256StringComparator(reader.int32())
                    LENGTH -> length = reader.int32()
                    SHA256 -> sha256 = reader.bytes()
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcSha256StringComparisonCondition(attributeIndex, salt, comparator, length, sha256, negate)
        }
    }
}

/**
 * `Sha256MembershipCondition`: matches a SHA-256 digest of the attribute against a set of digests. Not a data class,
 * because its byte arrays have no value equality.
 */
internal class UfcSha256MembershipCondition(
    val attributeIndex: Int,
    val salt: ByteArray,
    val sha256: List<ByteArray>,
    val negate: Boolean
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val SALT = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val SHA256 = (3 shl FIELD_SHIFT) or WIRE_LEN
        private const val NEGATE = (4 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..4

        fun decode(reader: UfcReader, base: UfcSha256MembershipCondition?): UfcSha256MembershipCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var salt = base?.salt ?: ByteArray(0)
            val sha256 = base?.sha256.orEmpty().toMutableList()
            var negate = base?.negate ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    SALT -> salt = reader.bytes()
                    SHA256 -> sha256.add(reader.bytes())
                    NEGATE -> negate = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcSha256MembershipCondition(attributeIndex, salt, sha256, negate)
        }
    }
}

/** `AttributePresenceCondition`. */
internal data class UfcAttributePresenceCondition(val attributeIndex: Int, val expectNull: Boolean) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val EXPECT_NULL = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..2

        fun decode(reader: UfcReader, base: UfcAttributePresenceCondition?): UfcAttributePresenceCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var expectNull = base?.expectNull ?: false
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    EXPECT_NULL -> expectNull = reader.bool()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcAttributePresenceCondition(attributeIndex, expectNull)
        }
    }
}

/** `VersionCondition`. */
internal data class UfcVersionCondition(
    val attributeIndex: Int,
    val comparator: UfcVersionComparator,
    val versionIndex: Int
) {
    internal companion object {
        private const val ATTRIBUTE_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val COMPARATOR = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val VERSION_INDEX = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..3

        fun decode(reader: UfcReader, base: UfcVersionCondition?): UfcVersionCondition {
            var attributeIndex = base?.attributeIndex ?: 0
            var comparator = base?.comparator ?: UfcVersionComparator.UNSPECIFIED
            var versionIndex = base?.versionIndex ?: 0
            reader.forEachField { tag ->
                when (tag) {
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    COMPARATOR -> comparator = UfcVersionComparator(reader.int32())
                    VERSION_INDEX -> versionIndex = reader.int32()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcVersionCondition(attributeIndex, comparator, versionIndex)
        }
    }
}

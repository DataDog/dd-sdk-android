/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.Companion.CONFIGURATION_ID_METADATA_KEY
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.ConfigurationError
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.Event
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.rules.RulesHashes
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.internal.serialization.ProtobufBase64
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionReason
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/**
 * The browser's core provider cases for rules (`core-provider.spec.ts`) and for the configuration ID
 * (`core-tracking.spec.ts`). The browser's names are in the comments.
 */
internal class FlagsCoreEvaluatorRulesTest {

    private val events = mutableListOf<Event>()
    private val codec = PortableFlagsConfigurationCodec()

    // region Selection

    @Test
    fun `M evaluate the rules with the current context W evaluate() {rules entry}`() {
        // "evaluates rules locally with the supplied context"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire())

        // When
        evaluator.setContext(context("user-1", "country" to "CA"))
        val canada = evaluator.evaluate(TEST_FLAG, false)
        evaluator.setContext(context("user-1", "country" to "US"))
        val unitedStates = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(canada.details.value).isTrue()
        assertThat(canada.details.variant).isEqualTo("on")
        assertThat(canada.details.reason).isEqualTo(ResolutionReason.SPLIT)
        assertThat(canada.details.flagMetadata["allocationKey"]).isEqualTo("fallback")
        assertThat(canada.flag?.doLog).isFalse()
        assertThat(unitedStates.details.value).isTrue()
        assertThat(unitedStates.details.variant).isEqualTo("on")
        assertThat(unitedStates.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
        assertThat(unitedStates.details.flagMetadata["allocationKey"]).isEqualTo("allocation")
        assertThat(unitedStates.flag?.doLog).isTrue()
    }

    @Test
    fun `M evaluate the context argument W evaluate() {another context set}`() {
        // The browser's resolve evaluates the context that OpenFeature passes, without the assignment token.
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire())
        evaluator.setContext(context("user-1", "country" to "CA"))

        // When
        val result = evaluator.evaluate(
            TEST_FLAG,
            false,
            context("user-1", "country" to "US", "dd_assignment_token" to "header.payload.signature")
        )

        // Then
        assertThat(result.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
        assertThat(result.details.flagMetadata["allocationKey"]).isEqualTo("allocation")
    }

    @Test
    fun `M match the saved context without the token W evaluate() {context argument with a token}`() {
        // Given
        val evaluator = evaluator()
        evaluator.setConfiguration(precomputedWire())
        val context = STATIC_CONTEXT.deepCopy().apply { addProperty("dd_assignment_token", "header.payload.signature") }

        // When
        val result = evaluator.evaluate(STATIC_FLAG, "default", context)

        // Then
        assertThat(result.details.value).isEqualTo("static-value")
        assertThat(context.has("dd_assignment_token")).isTrue()
    }

    @Test
    fun `M install it with the ID of its string W setConfiguration() {decoded configuration}`() {
        // Given
        val evaluator = evaluator()
        evaluator.setContext(US_SUBJECT)
        evaluator.setConfiguration(rulesWire())
        val stringId = configurationId(evaluator)
        val decoded = codec.decode(rulesWire())

        // When
        evaluator.setConfiguration(decoded)

        // Then
        assertThat(evaluator.configuration).isSameAs(decoded)
        assertThat(configurationId(evaluator)).isNotNull().isEqualTo(stringId)
        assertThat(events).containsExactly(Event.Ready, Event.ConfigurationChanged, Event.ConfigurationChanged)
    }

    @Test
    fun `M leave the assignment token out of targeting W evaluate() {rule on dd_assignment_token}`() {
        // "excludes the reserved assignment token from local targeting rules"
        val body = rulesBody()
        val country = Protobuf.field(5, "country")
        val start = indexOf(body, country)
        val renamed = body.copyOfRange(0, start) + Protobuf.field(5, "dd_assignment_token") +
            body.copyOfRange(start + country.size, body.size)
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire(ProtobufBase64.encode(renamed)))

        // When
        evaluator.setContext(context("user-1", "dd_assignment_token" to "US"))
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(result.details.reason).isEqualTo(ResolutionReason.SPLIT)
        assertThat(result.details.flagMetadata["allocationKey"]).isEqualTo("fallback")
    }

    @Test
    fun `M serve the rules W evaluate() {invalid precomputed entry}`() {
        // "stays ready and evaluates valid rules when the precomputed branch is invalid"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire(precomputed = JsonParser.parseString("""{"response":"{"}""")))

        // When
        val contextError = evaluator.setContext(context("user-1", "country" to "US"))
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(contextError).isNull()
        assertThat(result.details.value).isTrue()
        assertThat(result.details.variant).isEqualTo("on")
        assertThat(result.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
    }

    @Test
    fun `M serve the matching precomputed entry W evaluate() {invalid rules entry}`() {
        // "stays ready with matching precomputed data when the rules branch is invalid"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire("not base64", precomputed = precomputedEntry(STATIC_CONTEXT)))

        // When
        val contextError = evaluator.setContext(STATIC_CONTEXT)
        val result = evaluator.evaluate(STATIC_FLAG, "default")

        // Then
        assertThat(contextError).isNull()
        assertThat(result.details.value).isEqualTo("static-value")
        assertThat(result.details.variant).isEqualTo("static-variation")
    }

    @Test
    fun `M return the rules parse error W setContext() {precomputed entry for another context}`() {
        // "uses a rules parse error when mismatched precomputed data cannot fall back to rules"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire("not base64", precomputed = precomputedEntry(STATIC_CONTEXT)))

        // When
        val contextError = evaluator.setContext(context("other-user"))
        val result = evaluator.evaluate(STATIC_FLAG, "default")

        // Then
        assertThat(contextError).isEqualTo(ConfigurationError(ErrorCode.PARSE_ERROR, UNDECODABLE_RULES))
        assertThat(result.details.value).isEqualTo("default")
        assertThat(result.details.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(result.details.errorCode).isEqualTo(ErrorCode.PARSE_ERROR)
        assertThat(result.details.errorMessage).isEqualTo("Flag '$STATIC_FLAG': $UNDECODABLE_RULES")
        assertThat(result.errorCode).isEqualTo("PARSE_ERROR")
    }

    @Test
    fun `M serve the rules W evaluate() {precomputed entry for another context}`() {
        // "uses rules-based configuration when precomputed context does not match"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire(precomputed = precomputedEntry(STATIC_CONTEXT)))

        // When
        val contextError = evaluator.setContext(context("other-user", "country" to "US"))
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(contextError).isNull()
        assertThat(result.details.value).isTrue()
        assertThat(result.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
    }

    @Test
    fun `M shard the rules on the empty targetingKey W evaluate() {saved context without targetingKey}`() {
        // Given
        val evaluator = evaluator()
        val anonymous = JsonObject().apply { addProperty("plan", "free") }
        evaluator.setConfiguration(rulesWire(precomputed = precomputedEntry(anonymous)))

        // When
        val contextError = evaluator.setContext(context("", "plan" to "pro", "country" to "US"))
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(contextError).isNull()
        assertThat(result.errorCode).isNull()
        assertThat(result.details.value).isTrue()
        assertThat(result.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
    }

    @Test
    fun `M emit the browser's events W setConfiguration() {rules entries}`() {
        // "emits Ready when setConfiguration recovers from an invalid configuration", "emits ConfigurationChanged for
        // replacement configuration" and "emits Error when setConfiguration receives an invalid configuration"
        val evaluator = evaluator()
        val contextError = evaluator.setContext(JsonObject())

        // When
        evaluator.setConfiguration(rulesWire())
        val afterFirst = events.toList()
        evaluator.setConfiguration(rulesWire(etag = "new-rules-etag"))
        val afterReplacement = events.toList()
        evaluator.setConfiguration("""{"version":1}""")
        val result = evaluator.evaluate("missing-flag", true)

        // Then
        assertThat(contextError?.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        assertThat(afterFirst).containsExactly(Event.Ready, Event.ConfigurationChanged)
        assertThat(afterReplacement)
            .containsExactly(Event.Ready, Event.ConfigurationChanged, Event.ConfigurationChanged)
        assertThat(events.last()).isEqualTo(Event.Error(ErrorCode.PARSE_ERROR, NO_USABLE_CAPABILITY))
        assertThat(result.details.errorCode).isEqualTo(ErrorCode.PARSE_ERROR)
        assertThat(result.details.errorMessage).isEqualTo("Flag 'missing-flag': $NO_USABLE_CAPABILITY")
    }

    @Test
    fun `M return the rules parse error W setContext() {unreadable rules entry only}`() {
        // "uses parse errors for malformed configured capabilities"
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire("not base64"))

        // When
        val contextError = evaluator.setContext(JsonObject())
        val result = evaluator.evaluate("missing-flag", true)

        // Then
        assertThat(events).isEmpty()
        assertThat(contextError).isEqualTo(ConfigurationError(ErrorCode.PARSE_ERROR, UNDECODABLE_RULES))
        assertThat(result.details.value).isTrue()
        assertThat(result.details.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(result.details.errorMessage).isEqualTo("Flag 'missing-flag': $UNDECODABLE_RULES")
    }

    @Test
    fun `M serve the rules before the opt-out error W setContext() {opted-out subject, entry without a context}`() {
        // Steps 3 to 6 of the browser's selection: an entry without a context cannot serve an opted-out subject. The
        // rules serve the subject when they can be read. When they cannot, the opt-out error comes first.
        val withRules = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        withRules.setConfiguration(rulesWire(precomputed = precomputedEntry(context = null)))
        val withUnreadableRules = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        withUnreadableRules.setConfiguration(rulesWire("not base64", precomputed = precomputedEntry(context = null)))

        // When
        val rulesError = withRules.setContext(OPTED_OUT)
        val unreadableError = withUnreadableRules.setContext(OPTED_OUT)

        // Then
        assertThat(rulesError).isNull()
        assertThat(withRules.evaluate(TEST_FLAG, false).details.flagMetadata["allocationKey"]).isEqualTo("fallback")
        assertThat(unreadableError).isEqualTo(
            ConfigurationError(
                ErrorCode.INVALID_CONTEXT,
                "Precomputed configuration must match the opted-out subject and acknowledge experimentation opt-out"
            )
        )
    }

    @ParameterizedTest
    @CsvSource("DISABLED,allocation", "IMMEDIATE,fallback", "FUTURE_EXPERIMENTS_ONLY,fallback")
    fun `M give the evaluator the subject's opt-out policy W evaluate()`(
        mode: ExperimentationOptOutMode,
        allocationKey: String
    ) {
        // The opt-out skips the allocation that logs exposures, so a US subject gets the fallback allocation. The
        // allocation has no activation, so an opt-out for future experiments only skips it too.
        val evaluator = evaluator(mode)
        evaluator.setConfiguration(rulesWire())
        evaluator.setContext(OPTED_OUT)

        // When
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(result.details.flagMetadata["allocationKey"]).isEqualTo(allocationKey)
    }

    @Test
    fun `M return INVALID_CONTEXT W evaluate() {invalid opt-out timestamp}`() {
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        evaluator.setConfiguration(rulesWire())

        // When
        val contextError = evaluator.setContext(context("user", OPT_OUT_AT to "garbage"))
        val result = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(contextError?.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(result.details.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(result.errorCode).isEqualTo("INVALID_CONTEXT")
    }

    // endregion

    // region Results

    @Test
    fun `M return the evaluator's error codes W evaluate()`() {
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire())
        evaluator.setContext(US_SUBJECT)

        // When
        val missing = evaluator.evaluate("missing-flag", false)
        val wrongType = evaluator.evaluate(TEST_FLAG, "default")
        // Both allocations shard on the targeting key. ErrorCode has no TARGETING_KEY_MISSING.
        evaluator.setContext(JsonObject())
        val noTargetingKey = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(missing.details.errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
        assertThat(missing.details.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(missing.errorCode).isEqualTo("FLAG_NOT_FOUND")
        assertThat(missing.flag).isNull()
        assertThat(wrongType.details.value).isEqualTo("default")
        assertThat(wrongType.details.errorCode).isEqualTo(ErrorCode.TYPE_MISMATCH)
        assertThat(wrongType.errorCode).isEqualTo("TYPE_MISMATCH")
        assertThat(noTargetingKey.details.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(noTargetingKey.details.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(noTargetingKey.errorCode).isEqualTo("TARGETING_KEY_MISSING")
    }

    @Test
    fun `M return the DEFAULT reason and the split features W evaluate()`() {
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire(ProtobufBase64.encode(featureRules())))
        evaluator.setContext(context("user"))

        // When
        val served = evaluator.evaluate("feature-flag", false)
        val unallocated = evaluator.evaluate("unallocated-flag", false)

        // Then
        assertThat(served.details.value).isTrue()
        assertThat(served.details.reason).isEqualTo(ResolutionReason.STATIC)
        assertThat(served.details.flagMetadata["__dd_feature.color"]).isEqualTo("blue")
        assertThat(served.flag?.features).containsExactly(
            SplitFeature("color", "blue", listOf(SplitFeature.DESTINATION_HOOK, SplitFeature.DESTINATION_EXPOSURE))
        )
        assertThat(unallocated.details.value).isFalse()
        assertThat(unallocated.details.reason).isEqualTo(ResolutionReason.DEFAULT)
        assertThat(unallocated.details.errorCode).isNull()
        assertThat(unallocated.flag).isNull()
        assertThat(unallocated.errorCode).isNull()
    }

    @Test
    fun `M return the served assignment as a flag W evaluate() {rules entry}`() {
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire())
        evaluator.setContext(US_SUBJECT)

        // When
        val flag = checkNotNull(evaluator.evaluate(TEST_FLAG, false).flag)

        // Then
        assertThat(flag.variationType).isEqualTo("boolean")
        assertThat(flag.variationValue).isEqualTo("true")
        assertThat(flag.variationKey).isEqualTo("on")
        assertThat(flag.allocationKey).isEqualTo("allocation")
        assertThat(flag.reason).isEqualTo("TARGETING_MATCH")
        assertThat(flag.doLog).isTrue()
        assertThat(flag.observeFullEvaluationData).isFalse()
        assertThat(flag.extraLogging.length()).isZero()
    }

    @Test
    fun `M return the served assignment as a flag W evaluate() {precomputed entry}`() {
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire(precomputed = precomputedEntry(STATIC_CONTEXT)))
        evaluator.setContext(STATIC_CONTEXT)

        // When
        val result = evaluator.evaluate(STATIC_FLAG, "default")

        // Then
        assertThat(result.flag?.allocationKey).isEqualTo("static-allocation")
        assertThat(result.flag?.variationKey).isEqualTo("static-variation")
        assertThat(result.flag?.doLog).isTrue()
        assertThat(result.errorCode).isNull()
    }

    // endregion

    // region Configuration ID

    @Test
    fun `M give the MD5 digest of the identity string W evaluate()`() {
        val wire = rulesWire(fetchedAt = 1_731_939_819_456L, etag = "rules-etag")
        val evaluator = evaluator()
        evaluator.setConfiguration(wire)
        evaluator.setContext(US_SUBJECT)

        // When
        val configurationId = configurationId(evaluator)
        val identity = checkNotNull(codec.identity(codec.decode(wire)))

        // Then
        assertThat(configurationId as? String).isEqualTo(RulesHashes.md5Hex(identity)).matches("[0-9a-f]{32}")
        val rules = JsonParser.parseString(identity).asJsonObject.getAsJsonObject("rules")
        assertThat(rules.keySet()).containsExactly("response")
    }

    @Test
    fun `M keep the ID W setConfiguration() {only retrieval metadata changes}`() {
        // "keeps precomputed exposures deduplicated when only retrieval metadata changes", and the same for rules
        val evaluator = evaluator()
        evaluator.setContext(STATIC_CONTEXT)
        evaluator.setConfiguration(precomputedWire(fetchedAt = 1L, etag = "first"))
        val precomputedFirst = configurationId(evaluator, STATIC_FLAG, "default")
        evaluator.setConfiguration(precomputedWire(fetchedAt = 2L, etag = "second"))
        val precomputedSecond = configurationId(evaluator, STATIC_FLAG, "default")

        evaluator.setContext(US_SUBJECT)
        evaluator.setConfiguration(rulesWire(fetchedAt = 1L, etag = "first"))
        val rulesFirst = configurationId(evaluator)
        evaluator.setConfiguration(rulesWire(fetchedAt = 2L, etag = "second"))
        val rulesSecond = configurationId(evaluator)

        // Then
        assertThat(precomputedFirst).isNotNull().isEqualTo(precomputedSecond)
        assertThat(rulesFirst).isNotNull().isEqualTo(rulesSecond).isNotEqualTo(precomputedFirst)
    }

    @Test
    fun `M keep the ID W setConfiguration() {rebuilt rules, but not another flag}`() {
        // "deduplicates rebuilt rules while still detecting content changes"
        val body = rulesBody()
        val createdAt = Protobuf.field(1, Protobuf.varintField(1, 0) + Protobuf.varintField(2, 0))
        assertThat(body.copyOfRange(0, createdAt.size)).isEqualTo(createdAt)
        val rebuilt = Protobuf.field(1, Protobuf.varintField(1, 0) + Protobuf.varintField(2, 1)) +
            body.copyOfRange(createdAt.size, body.size)
        val evaluator = evaluator()
        evaluator.setContext(US_SUBJECT)
        evaluator.setConfiguration(rulesWire())
        val first = evaluator.evaluate(TEST_FLAG, false)

        // When
        evaluator.setConfiguration(rulesWire(ProtobufBase64.encode(rebuilt)))
        val afterRebuild = evaluator.evaluate(TEST_FLAG, false)
        evaluator.setConfiguration(rulesWire(ProtobufBase64.encode(body + Protobuf.flagEntry("another-flag"))))
        val afterChange = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(afterRebuild.details).isEqualTo(first.details)
        assertThat(afterChange.details.variant).isEqualTo(first.details.variant)
        assertThat(afterChange.details.flagMetadata[CONFIGURATION_ID_METADATA_KEY])
            .isNotNull()
            .isNotEqualTo(first.details.flagMetadata[CONFIGURATION_ID_METADATA_KEY])
    }

    @Test
    fun `M change the ID W setConfiguration() {precomputed createdAt changes}`() {
        // "emits another exposure when the precomputed configuration timestamp changes", and "keeps exposure
        // deduplication when the core provider configuration identity is unchanged"
        val evaluator = evaluator()
        evaluator.setContext(STATIC_CONTEXT)
        evaluator.setConfiguration(precomputedWire())
        val first = configurationId(evaluator, STATIC_FLAG, "default")

        // When
        evaluator.setConfiguration(precomputedWire())
        val same = configurationId(evaluator, STATIC_FLAG, "default")
        evaluator.setConfiguration(precomputedWire(createdAt = "2026-07-07T00:00:00.000Z"))
        val changed = configurationId(evaluator, STATIC_FLAG, "default")

        // Then
        assertThat(same).isNotNull().isEqualTo(first)
        assertThat(changed).isNotNull().isNotEqualTo(first)
    }

    @Test
    fun `M change the ID W setConfiguration() {rules of a mixed configuration change}`() {
        // "keeps rules identities for contexts outside a mixed precomputed snapshot"
        val evaluator = evaluator()
        evaluator.setContext(context("rules-user", "country" to "US"))
        evaluator.setConfiguration(rulesWire(precomputed = precomputedEntry(STATIC_CONTEXT)))
        val first = evaluator.evaluate(TEST_FLAG, false)

        // When
        val changedRules = ProtobufBase64.encode(rulesBody() + Protobuf.flagEntry("another-flag"))
        evaluator.setConfiguration(rulesWire(changedRules, precomputed = precomputedEntry(STATIC_CONTEXT)))
        val changed = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(first.details.reason).isNotEqualTo(ResolutionReason.ERROR)
        assertThat(changed.details.variant).isEqualTo(first.details.variant)
        assertThat(changed.details.flagMetadata[CONFIGURATION_ID_METADATA_KEY])
            .isNotNull()
            .isNotEqualTo(first.details.flagMetadata[CONFIGURATION_ID_METADATA_KEY])
    }

    @Test
    fun `M put the ID only on served values that log exposures W evaluate()`() {
        // The browser's withCoreConfigurationId: a served value with doLog, a variant and an allocation key.
        val evaluator = evaluator()
        evaluator.setConfiguration(rulesWire())
        evaluator.setContext(US_SUBJECT)

        // When
        val logged = evaluator.evaluate(TEST_FLAG, false)
        val missing = evaluator.evaluate("missing-flag", false)
        evaluator.setContext(context("user-1", "country" to "CA"))
        val notLogged = evaluator.evaluate(TEST_FLAG, false)

        // Then
        assertThat(logged.details.flagMetadata).containsKey(CONFIGURATION_ID_METADATA_KEY)
        assertThat(missing.details.flagMetadata).doesNotContainKey(CONFIGURATION_ID_METADATA_KEY)
        assertThat(notLogged.details.flagMetadata).doesNotContainKey(CONFIGURATION_ID_METADATA_KEY)
    }

    @Test
    fun `M use the browser's fallback ID W setConfiguration() {configuration without identity}`() {
        // The browser falls back to core-configuration-<n> when computeConfigurationId throws.
        val configuration = codec.decode(rulesWire())
        val mockCodec = mock<PortableFlagsConfigurationCodec> {
            on { decode(any()) } doReturn configuration
            on { identity(any<PortableFlagsConfiguration>()) } doReturn null
        }
        val evaluator = FlagsCoreEvaluator(codec = mockCodec, onEvent = { events.add(it) })
        evaluator.setContext(US_SUBJECT)

        // When
        evaluator.setConfiguration(rulesWire())
        val first = configurationId(evaluator)
        evaluator.setConfiguration(rulesWire())
        val second = configurationId(evaluator)

        // Then
        assertThat(first).isEqualTo("core-configuration-1")
        assertThat(second).isEqualTo("core-configuration-2")
    }

    // endregion

    private fun evaluator(mode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED) =
        FlagsCoreEvaluator(experimentationOptOutMode = mode, onEvent = { events.add(it) })

    private fun configurationId(
        evaluator: FlagsCoreEvaluator,
        flagKey: String = TEST_FLAG,
        defaultValue: Any = false
    ): Any? = evaluator.evaluate(flagKey, defaultValue).details.flagMetadata[CONFIGURATION_ID_METADATA_KEY]

    private fun rulesBody(): ByteArray = checkNotNull(ProtobufBase64.decode(RULES_RESPONSE))

    private fun indexOf(bytes: ByteArray, part: ByteArray): Int =
        (0..bytes.size - part.size).first { start -> part.indices.all { bytes[start + it] == part[it] } }

    /**
     * `feature-flag` serves `on` (true) with the reason STATIC from an allocation that logs exposures, with the
     * feature `color` for the hook and exposures. `unallocated-flag` has no allocation.
     */
    private fun featureRules(): ByteArray {
        val feature = Protobuf.field(1, "color") + Protobuf.field(2, "blue") + Protobuf.field(5, "HOOK") +
            Protobuf.field(5, "EXPOSURE")
        val split = Protobuf.varintField(4, 3) + Protobuf.field(5, feature)
        val allocation = Protobuf.field(1, "static") + Protobuf.field(4, split) + Protobuf.varintField(5, 1)
        return Protobuf.flagEntry("feature-flag", Protobuf.field(4, allocation)) +
            Protobuf.flagEntry("unallocated-flag") + Protobuf.field(5, "on")
    }

    private fun rulesWire(
        response: String = RULES_RESPONSE,
        precomputed: JsonElement? = null,
        fetchedAt: Long? = null,
        etag: String? = null
    ): String = JsonObject().apply {
        addProperty("version", 1)
        precomputed?.let { add("precomputed", it) }
        add(
            "rules",
            JsonObject().apply {
                addProperty("response", response)
                fetchedAt?.let { addProperty("fetchedAt", it) }
                etag?.let { addProperty("etag", it) }
            }
        )
    }.toString()

    private fun precomputedWire(
        createdAt: String = CREATED_AT,
        fetchedAt: Long? = null,
        etag: String? = null
    ): String = JsonObject().apply {
        addProperty("version", 1)
        add("precomputed", precomputedEntry(STATIC_CONTEXT, createdAt, fetchedAt, etag))
    }.toString()

    private fun precomputedEntry(
        context: JsonObject?,
        createdAt: String = CREATED_AT,
        fetchedAt: Long? = null,
        etag: String? = null
    ): JsonObject = JsonObject().apply {
        val response = """{"data":{"attributes":{"createdAt":"$createdAt","flags":{"$STATIC_FLAG":{
            "allocationKey":"static-allocation","variationKey":"static-variation","variationType":"string",
            "variationValue":"static-value","reason":"TARGETING_MATCH","doLog":true}}}}}"""
        addProperty("response", response)
        context?.let { add("context", it) }
        fetchedAt?.let { addProperty("fetchedAt", it) }
        etag?.let { addProperty("etag", it) }
    }

    /** Writes protobuf fields, for small rules configurations. The SDK has no protobuf encoder. */
    private object Protobuf {
        fun varint(value: Long): ByteArray {
            var remaining = value
            val bytes = mutableListOf<Byte>()
            while (remaining >= 0x80) {
                bytes.add(((remaining and 0x7F) or 0x80).toByte())
                remaining = remaining ushr 7
            }
            bytes.add(remaining.toByte())
            return bytes.toByteArray()
        }

        fun varintField(number: Int, value: Long): ByteArray = varint(number.toLong() shl 3) + varint(value)

        fun field(number: Int, bytes: ByteArray): ByteArray =
            varint((number.toLong() shl 3) or 2) + varint(bytes.size.toLong()) + bytes

        fun field(number: Int, text: String): ByteArray = field(number, text.toByteArray(Charsets.UTF_8))

        /** A `flags` entry: a Boolean flag whose only variation is `true`, with the key `strings[0]`. */
        fun flagEntry(key: String, allocations: ByteArray = ByteArray(0)): ByteArray {
            val flag = varintField(2, 4) + field(3, varintField(5, 1)) + allocations
            return field(3, field(1, key) + field(2, flag))
        }
    }

    private companion object {
        /**
         * The browser's rules fixture (`rules-v1-wire.json`): `test-flag` serves `on` (true) from `allocation`, which
         * logs exposures, to a subject in `US`, and from `fallback`, which does not, to any other subject. Both
         * allocations shard on the targeting key.
         */
        const val RULES_RESPONSE = "CgQIABAAEgRwcm9kGm0KCXRlc3QtZmxhZxJgCAAQBBoECAAoASIsCgphbGxvY2F0aW9uEAAaDBIKCgRz" +
            "YWx0EAEYZCIMCgQIABBkEAAYByABKAEiJgoIZmFsbGJhY2saDBIKCgRzYWx0EAEYZCIMCgQIABBkEAAYByACIgYSBAoCCAMiAgoAKgJv" +
            "bioDb2ZmKgJVUyoHY291bnRyeTIEXlVTJDoJCgExCgEyCgEzSgYqBAgAEAJQAA=="
        const val TEST_FLAG = "test-flag"
        const val STATIC_FLAG = "static-flag"
        const val CREATED_AT = "2026-07-06T23:01:56.822Z"
        const val OPT_OUT_AT = "dd_experimentation_opt_out_at"
        const val UNDECODABLE_RULES = "Rules configuration response could not be decoded"
        const val NO_USABLE_CAPABILITY = "Flags configuration contains no usable capability"
        val STATIC_CONTEXT: JsonObject = context("static-user", "plan" to "free")
        val US_SUBJECT: JsonObject = context("user-1", "country" to "US")
        val OPTED_OUT: JsonObject = context("user", "country" to "US", OPT_OUT_AT to "2026-01-01T00:00:00Z")

        fun context(targetingKey: String, vararg attributes: Pair<String, String>): JsonObject = JsonObject().apply {
            addProperty("targetingKey", targetingKey)
            attributes.forEach { (key, value) -> addProperty(key, value) }
        }
    }
}

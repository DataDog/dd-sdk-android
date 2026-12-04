/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.ConfigurationError
import com.datadog.android.flags.model.ErrorCode
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * The experimentation opt-out cases of the browser SDK (`experimentation-opt-out.spec.ts`), for the evaluation-only
 * core: the configuration must acknowledge the opt-out policy that the current context asks for.
 */
internal class FlagsCoreEvaluatorOptOutTest {

    // region Disabled mode

    @ParameterizedTest
    @ValueSource(strings = ["immediate", "future_experiments_only"])
    fun `M return INVALID_CONTEXT W setContext() {disabled mode, configuration acknowledges an opt-out}`(
        acknowledgedMode: String
    ) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.DISABLED)
        evaluator.setConfiguration(wire(OPTED_OUT, filtered(acknowledgedMode)))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
        assertThat(evaluator.resolve(FLAG, false).errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M serve an unmarked configuration W setContext() {disabled mode, context with an opt-out}`(
        withSavedContext: Boolean
    ) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.DISABLED)
        evaluator.setConfiguration(wire(OPTED_OUT.takeIf { withSavedContext }, evaluationOptions = null))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isNull()
        assertThat(evaluator.resolve(FLAG, false).value).isTrue()
    }

    @Test
    fun `M ignore an invalid timestamp W setContext() {disabled mode}`() {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.DISABLED)
        val context = OPTED_OUT.deepCopy().apply { addProperty(OPT_OUT_AT, "garbage") }
        evaluator.setConfiguration(wire(context, evaluationOptions = null))

        // When
        val error = evaluator.setContext(context)

        // Then
        assertThat(error).isNull()
        assertThat(evaluator.resolve(FLAG, false).value).isTrue()
    }

    // endregion

    // region Enabled modes

    @ParameterizedTest
    @CsvSource("IMMEDIATE,immediate", "FUTURE_EXPERIMENTS_ONLY,future_experiments_only")
    fun `M return INVALID_CONTEXT W setContext() {eligible subject, configuration acknowledges an opt-out}`(
        mode: ExperimentationOptOutMode,
        acknowledgedMode: String
    ) {
        // Given
        val evaluator = evaluator(mode)
        evaluator.setConfiguration(wire(ELIGIBLE, filtered(acknowledgedMode)))

        // When
        val error = evaluator.setContext(ELIGIBLE)

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["null", "true", "false", "42", "{}", "[]", "\"\"", "\"garbage\"", "\"2026-01-01 00:00:00Z\""]
    )
    fun `M return INVALID_CONTEXT W setContext() {invalid opt-out input}`(value: String) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        val invalid = OPTED_OUT.deepCopy().apply { add(OPT_OUT_AT, JsonParser.parseString(value)) }

        // When
        val withoutConfiguration = evaluator.setContext(invalid)
        evaluator.setConfiguration(wire(invalid, immediateAcknowledgement(JsonParser.parseString("true"))))
        val withConfiguration = evaluator.setContext(invalid)

        // Then
        // Like the browser, the opt-out input is checked first, even before the configuration.
        assertThat(withoutConfiguration).isEqualTo(INVALID_OPT_OUT)
        assertThat(withConfiguration).isEqualTo(INVALID_OPT_OUT)
        assertThat(evaluator.resolve(FLAG, false).errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
    }

    @Test
    fun `M return INVALID_CONTEXT W setContext() {invalid opt-out input, invalid wire installed}`() {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        val invalid = OPTED_OUT.deepCopy().apply { addProperty(OPT_OUT_AT, "garbage") }
        evaluator.setConfiguration("not JSON")

        // When
        val error = evaluator.setContext(invalid)

        // Then
        // Like the browser, the opt-out input is checked before the decoding error of the configuration.
        assertThat(error).isEqualTo(INVALID_OPT_OUT)
        assertThat(evaluator.resolve(FLAG, false).errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "false", "\"true\"", "1", "null"])
    fun `M return INVALID_CONTEXT W setContext() {immediate mode, missing or wrong acknowledgement}`(ack: String) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        val options = if (ack == "missing") null else immediateAcknowledgement(JsonParser.parseString(ack))
        evaluator.setConfiguration(wire(OPTED_OUT, options))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isEqualTo(OPT_OUT_MISMATCH)
    }

    @ParameterizedTest
    @ValueSource(strings = ["absent", "immediate"])
    fun `M serve the configuration W setContext() {immediate mode, acknowledged opt-out}`(mode: String) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        val options = immediateAcknowledgement(JsonParser.parseString("true")).apply {
            if (mode != "absent") addProperty(OPT_OUT_MODE, mode)
        }
        evaluator.setConfiguration(wire(OPTED_OUT, options))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isNull()
        assertThat(evaluator.resolve(FLAG, false).value).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["null", "\"future_experiments_only\""])
    fun `M return INVALID_CONTEXT W setContext() {immediate mode, acknowledgement of another mode}`(mode: String) {
        // Given
        // Only an absent mode counts as immediate: the browser checks for undefined, so null does not.
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        val options = immediateAcknowledgement(JsonParser.parseString("true")).apply {
            add(OPT_OUT_MODE, JsonParser.parseString(mode))
        }
        evaluator.setConfiguration(wire(OPTED_OUT, options))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isEqualTo(OPT_OUT_MISMATCH)
    }

    @Test
    fun `M return INVALID_CONTEXT W setContext() {immediate mode, configuration without a context}`() {
        // Given
        // An opted-out subject needs a configuration computed for that subject.
        val evaluator = evaluator(ExperimentationOptOutMode.IMMEDIATE)
        evaluator.setConfiguration(wire(context = null, immediateAcknowledgement(JsonParser.parseString("true"))))

        // When
        val error = evaluator.setContext(OPTED_OUT)

        // Then
        assertThat(error).isEqualTo(OPT_OUT_MISMATCH)
    }

    @ParameterizedTest
    @EnumSource(ExperimentationOptOutMode::class, names = ["IMMEDIATE", "FUTURE_EXPERIMENTS_ONLY"])
    fun `M serve an unmarked configuration W setContext() {enabled mode, eligible subject}`(
        mode: ExperimentationOptOutMode
    ) {
        // Given
        val evaluator = evaluator(mode)
        evaluator.setConfiguration(wire(ELIGIBLE, evaluationOptions = null))

        // When
        val error = evaluator.setContext(ELIGIBLE)

        // Then
        assertThat(error).isNull()
        assertThat(evaluator.resolve(FLAG, false).value).isTrue()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            PRECISE_CUTOFF, "2026-10-19T08:00:00.123456789-04:00", "2026-10-19T14:00:00.123456789+02:00",
            "2026-10-19t12:00:00.123456789z", "2026-10-19T12:00:00.1234567890Z", "2026-10-19T12:00:00.1234567899Z"
        ]
    )
    fun `M serve the configuration W setContext() {future mode, equivalent acknowledgement}`(cutoff: String) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY)
        evaluator.setConfiguration(wire(PRECISE, futureAcknowledgement(cutoff)))

        // When
        val error = evaluator.setContext(PRECISE)
        val otherError = evaluator.setContext(
            PRECISE.deepCopy().apply { addProperty(OPT_OUT_AT, "2026-10-19T12:00:00.123456790Z") }
        )

        // Then
        assertThat(error).isNull()
        assertThat(otherError?.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
    }

    @ParameterizedTest
    @CsvSource(
        "2026-10-19T12:00:00.123456788Z,future_experiments_only",
        "2026-10-19T12:00:00.123456790Z,future_experiments_only",
        "$PRECISE_CUTOFF,immediate",
        "'',future_experiments_only"
    )
    fun `M return INVALID_CONTEXT W setContext() {future mode, wrong cutoff or mode}`(cutoff: String, mode: String) {
        // Given
        val evaluator = evaluator(ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY)
        evaluator.setConfiguration(wire(PRECISE, futureAcknowledgement(cutoff, mode)))

        // When
        val error = evaluator.setContext(PRECISE)

        // Then
        assertThat(error).isEqualTo(OPT_OUT_MISMATCH)
    }

    @ParameterizedTest
    @ValueSource(strings = ["2026-10-19t12:00:00.123456789z", "2026-10-19t08:00:00.123456789999-04:00"])
    fun `M serve the configuration W setContext() {future mode, subject timestamp in another form}`(
        timestamp: String
    ) {
        // Given
        val supplied = PRECISE.deepCopy().apply { addProperty(OPT_OUT_AT, timestamp) }
        val evaluator = evaluator(ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY)
        evaluator.setConfiguration(wire(supplied, futureAcknowledgement(PRECISE_CUTOFF)))

        // When
        val error = evaluator.setContext(supplied)

        // Then
        assertThat(error).isNull()
        assertThat(evaluator.resolve(FLAG, false).value).isTrue()
    }

    // endregion

    // region Timestamps

    @ParameterizedTest
    @ValueSource(
        strings = [
            "2026-01-01T00:00:00Z", "2099-01-01T00:00:00.123456789Z", "2024-02-29T23:59:59-04:30",
            "2000-02-29T00:00:00+05:45", "2026-01-01T00:00:00.1Z", "2026-01-01T00:00:00.123Z",
            "2026-01-01T00:00:00.123456+01:30", "0000-01-01T00:00:00Z", "9999-12-31T23:59:59.999999999Z",
            "2026-01-01t00:00:00Z", "2026-01-01T00:00:00z", "2026-01-01T00:00:00.1234567890Z",
            "2026-01-01t00:00:00.123456789999z"
        ]
    )
    fun `M accept the browser's valid timestamps W policy()`(timestamp: String) {
        // Given
        val context = ELIGIBLE.deepCopy().apply { addProperty(OPT_OUT_AT, timestamp) }

        // When
        val policy = PrecomputedOptOut.policy(context, ExperimentationOptOutMode.IMMEDIATE)

        // Then
        assertThat(policy).isEqualTo(PrecomputedOptOut.Policy.OptedOut(ExperimentationOptOutMode.IMMEDIATE, timestamp))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "2026-01-01", "2026-01-01T00:00:00", "2026-02-29T00:00:00Z", "1900-02-29T00:00:00Z",
            "2026-04-31T00:00:00Z", "2026-13-01T00:00:00Z", "2026-01-01T24:00:00Z", "2026-01-01T00:60:00Z",
            "2026-01-01T00:00:60Z", "2026-01-01T00:00:00+24:00", "2026-01-01T00:00:00+00:60", "2026-01-01 00:00:00Z",
            "2026-01-01T00:00:00 UTC", "2026-01-01T00:00:00+0000", "2026-01-01T00:00:00\u221205:00",
            "2026-01-01T00:00:00.Z", " 2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z ", "2026-01-01T00:00:00Z\n",
            "0000-01-01T00:00:00+01:00", "9999-12-31T23:59:59-00:01", "not-a-timestamp"
        ]
    )
    fun `M reject the browser's invalid timestamps W policy()`(timestamp: String) {
        // Given
        val context = ELIGIBLE.deepCopy().apply { addProperty(OPT_OUT_AT, timestamp) }

        // When
        val policy = PrecomputedOptOut.policy(context, ExperimentationOptOutMode.IMMEDIATE)

        // Then
        assertThat(policy).isNull()
    }

    @ParameterizedTest
    @CsvSource(
        "2026-10-19t12:00:00.123456789999z,2026-10-19T12:00:00.123456789Z",
        "2026-10-19t08:00:00.123456789999-04:00,2026-10-19T12:00:00.123456789Z",
        "1969-12-31t23:59:59.999999999999z,1969-12-31T23:59:59.999999999Z",
        "2026-10-19T12:00:00.1Z,2026-10-19T12:00:00.100Z"
    )
    fun `M match the browser's equivalent timestamps W acknowledges()`(subject: String, acknowledged: String) {
        // Given
        val context = ELIGIBLE.deepCopy().apply { addProperty(OPT_OUT_AT, subject) }
        val policy = PrecomputedOptOut.policy(context, ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY)
            as PrecomputedOptOut.Policy.OptedOut

        // When
        val acknowledges =
            ExperimentationOptOut.acknowledges(futureAcknowledgement(acknowledged), policy.mode, policy.cutoff)

        // Then
        assertThat(acknowledges).isTrue()
    }

    // endregion

    private fun evaluator(mode: ExperimentationOptOutMode) =
        FlagsCoreEvaluator(experimentationOptOutMode = mode, onEvent = {})

    /** The browser's `filtered` snapshot: it acknowledges an opt-out in [mode], at the subject's cutoff. */
    private fun filtered(mode: String) = JsonObject().apply {
        addProperty(OPT_OUT, true)
        addProperty(OPT_OUT_MODE, mode)
        addProperty(OPT_OUT_AT, CUTOFF)
    }

    private fun immediateAcknowledgement(optOut: JsonElement) = JsonObject().apply { add(OPT_OUT, optOut) }

    private fun futureAcknowledgement(cutoff: String, mode: String = "future_experiments_only") = JsonObject().apply {
        addProperty(OPT_OUT_MODE, mode)
        addProperty(OPT_OUT_AT, cutoff)
    }

    private fun wire(context: JsonObject?, evaluationOptions: JsonObject?): String {
        val attributes = JsonObject().apply {
            addProperty("createdAt", "2026-10-19T12:00:00Z")
            evaluationOptions?.let { add("evaluation_options", it) }
            add(
                "flags",
                JsonObject().apply {
                    add(
                        FLAG,
                        JsonObject().apply {
                            addProperty("allocationKey", "ordinary")
                            addProperty("variationKey", "on")
                            addProperty("variationType", "boolean")
                            addProperty("variationValue", true)
                            addProperty("reason", "TARGETING_MATCH")
                            addProperty("doLog", false)
                        }
                    )
                }
            )
        }
        val response = JsonObject().apply { add("data", JsonObject().apply { add("attributes", attributes) }) }
        return JsonObject().apply {
            addProperty("version", 1)
            add(
                "precomputed",
                JsonObject().apply {
                    addProperty("response", response.toString())
                    context?.let { add("context", it) }
                }
            )
        }.toString()
    }

    private companion object {
        const val FLAG = "boolean"
        const val OPT_OUT = "experimentation_opt_out"
        const val OPT_OUT_MODE = "experimentation_opt_out_mode"
        const val OPT_OUT_AT = "dd_experimentation_opt_out_at"
        const val CUTOFF = "2026-10-19T12:00:00Z"
        const val PRECISE_CUTOFF = "2026-10-19T12:00:00.123456789Z"

        val ELIGIBLE: JsonObject = JsonParser.parseString("""{"targetingKey":"subject","country":"US"}""").asJsonObject
        val OPTED_OUT: JsonObject = ELIGIBLE.deepCopy().apply { addProperty(OPT_OUT_AT, CUTOFF) }
        val PRECISE: JsonObject = ELIGIBLE.deepCopy().apply { addProperty(OPT_OUT_AT, PRECISE_CUTOFF) }

        val CONTEXT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed flags configuration does not match the current context"
        )
        val OPT_OUT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed configuration must match the opted-out subject and acknowledge experimentation opt-out"
        )
        val INVALID_OPT_OUT =
            ConfigurationError(ErrorCode.INVALID_CONTEXT, ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
    }
}

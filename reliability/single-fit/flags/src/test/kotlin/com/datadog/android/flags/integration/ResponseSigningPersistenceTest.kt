/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.integration

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.model.EvaluationContext
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/** Response-signing persistence: the trust scope, the response consent and the per-mode entries in the data store. */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class ResponseSigningPersistenceTest : ResponseSigningClientTestBase() {

    @Test
    fun `M defer persistence W resolveBooleanValue() {observe scope not established}`() {
        // Given
        create(ResponseSigningMode.OBSERVE)
        // When
        val actual = critical()
        // Then
        assertThat(actual).isFalse()
        assertThat(store.operations).isZero()
    }

    @Test
    fun `M bound persistence W setEvaluationContext() {attributes and environment change}`() {
        // Given
        create(ResponseSigningMode.OBSERVE)
        // When
        repeat(3) { index ->
            testedClient.setEvaluationContext(EvaluationContext("subject", mapOf("counter" to "$index")))
            queue.removeFirst().run()
        }
        fakeDatadogContext = fakeDatadogContext.copy(env = "other-environment")
        fetch()
        // Then
        assertThat(store.values).hasSize(1)
        assertThat(store.writtenScopes.toSet()).hasSize(4)
    }

    @Test
    fun `M retain response consent W setEvaluationContext() {observe persistence}`() {
        // Given
        create(ResponseSigningMode.OBSERVE)
        // When
        fetch()
        // Then
        assertThat(store.values.values.single()).contains("\"observeFullEvaluationData\":false")
        // When
        observeFullEvaluationData = true
        fetch("other-subject")
        // Then
        assertThat(store.values.values.single()).contains("\"observeFullEvaluationData\":true")
    }

    @Test
    fun `M restore only matching trust scope W setEvaluationContext() {observe restart}`() {
        // Given
        fetched(ResponseSigningMode.OBSERVE)
        assertThat(store.values).hasSize(1)
        responseKind = "403"
        // When
        fetched(ResponseSigningMode.OBSERVE)
        // Then
        assertThat(critical()).isTrue()
        // When
        fakeDatadogContext = fakeDatadogContext.copy(clientToken = "different-token")
        fetched(ResponseSigningMode.OBSERVE)
        // Then
        assertThat(critical()).isFalse()
        assertThat(store.values).hasSize(1)
    }

    @ParameterizedTest
    @EnumSource(ResponseSigningMode::class)
    fun `M preserve response consent W resolve() {assigned and missing flags}`(mode: ResponseSigningMode) {
        // Given
        create(mode)
        for (consent in listOf(false, true)) {
            observeFullEvaluationData = consent
            fetch()
            // When
            val assigned = testedClient.resolve("critical-demo", false)
            val missing = testedClient.resolve("missing", false)
            // Then
            assertThat(assigned.value).isTrue()
            assertThat(assigned.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", consent)
            assertThat(missing.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", consent)
        }
    }

    @Test
    fun `M persist under the emitted scope W setEvaluationContext() {OBSERVE, transport changed the token}`() {
        // Given
        fetched(ResponseSigningMode.OBSERVE)
        val preparedScope = store.writtenScopes.last()
        stubCore.stopFeatures()
        create(ResponseSigningMode.OBSERVE)
        responseKind = "emitted-token"
        // When
        fetch()
        // Then
        assertThat(critical()).isTrue()
        assertThat(store.writtenScopes.last()).isNotEqualTo(preparedScope)
    }

    @ParameterizedTest
    @EnumSource(ResponseSigningMode::class, names = ["OFF", "REQUIRED"])
    fun `M remove the other mode's persisted entries W build() {mode change}`(mode: ResponseSigningMode) {
        // Given: an OFF entry, then an OBSERVE entry for the same client name.
        fetched(null)
        stubCore.stopFeatures()
        fetched(ResponseSigningMode.OBSERVE)
        stubCore.stopFeatures()
        assertThat(store.values.keys).anyMatch { it.contains("signing-v1-observe-state-") }
        assertThat(store.values.keys).anyMatch { !it.contains("signing-v1-observe-state-") }
        // When
        create(mode)
        // Then
        assertThat(store.values.keys).noneMatch { it.contains("signing-v1-observe-state-") }
        if (mode == ResponseSigningMode.REQUIRED) {
            assertThat(store.values).isEmpty()
        } else {
            assertThat(store.values).isNotEmpty()
        }
    }

    @Test
    fun `M keep another client's cache W build() {name ends with the observe suffix}`() {
        // Given
        create(null, name = "a-signing-v1-observe")
        fetch()
        val persisted = store.values.keys.toSet()
        assertThat(persisted).isNotEmpty()
        stubCore.stopFeatures()
        // When
        create(null, name = "a")
        // Then
        assertThat(store.values.keys).containsAll(persisted)
    }

    @ParameterizedTest
    @ValueSource(strings = ["unsigned", "tampered"])
    fun `M persist no flag data W setEvaluationContext() {required rejects the response}`(kind: String) {
        // Given
        create(ResponseSigningMode.REQUIRED)
        responseKind = kind
        // When
        fetch()
        // Then
        assertError()
        assertThat(store.values).isEmpty()
        assertThat(store.operations).isZero()
        // When the app restarts and the next fetch fails
        stubCore.stopFeatures()
        responseKind = "403"
        fetched(ResponseSigningMode.REQUIRED)
        // Then
        assertThat(critical()).isFalse()
        assertThat(store.values).isEmpty()
        assertThat(store.operations).isZero()
    }
}

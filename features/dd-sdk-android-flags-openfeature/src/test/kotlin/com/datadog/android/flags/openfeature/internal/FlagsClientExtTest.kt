/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal

import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsContextSupersededException
import com.datadog.android.flags.FlagsInitializationTimeoutException
import com.datadog.android.flags.FlagsInvalidContextException
import com.datadog.android.flags.StateObservable
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CancellationException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.STRICT_STUBS)
@ForgeConfiguration(BaseConfigurator::class)
internal class FlagsClientExtTest {

    @Test
    fun `M throw InvalidContextError W setEvaluationContextSuspend() {callback onFailure invalid context}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val stubError = mock<FlagsInvalidContextException>()
        whenever(stubError.message).thenReturn(errorMessage)
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(stubError)
            Unit
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.InvalidContextError::class.java)
            .hasMessage(errorMessage)
    }

    @Test
    fun `M throw GeneralError W setEvaluationContextSuspend() {callback onFailure other IllegalArgumentException}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(IllegalArgumentException(errorMessage))
            Unit
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage(errorMessage)
    }

    @Test
    fun `M cancel W setEvaluationContextSuspend() {failure already published as a provider error}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val error = IllegalStateException(errorMessage)
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(error)
            Unit
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context, isPublished = { it === error })
            }
        }.isInstanceOf(CancellationException::class.java)
    }

    @Mock
    lateinit var mockFlagsClient: FlagsClient

    @Mock
    lateinit var stubStateObservable: StateObservable

    @BeforeEach
    fun `set up`() {
        whenever(mockFlagsClient.state).thenReturn(stubStateObservable)
        whenever(stubStateObservable.getCurrentState()).thenReturn(FlagsClientState.Ready)
    }

    @ParameterizedTest
    @MethodSource("stateOutcomes")
    fun `M return state outcome W setEvaluationContextSuspend() {callback onSuccess}`(
        currentState: FlagsClientState,
        expectedOutcome: ContextUpdateOutcome,
        @StringForgery targetingKey: String
    ) = runTest {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val contextCaptor = argumentCaptor<EvaluationContext>()
        whenever(stubStateObservable.getCurrentState()).thenReturn(currentState)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onSuccess()
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When
        val result = mockFlagsClient.setEvaluationContextSuspend(context)

        // Then
        verify(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())
        assertThat(contextCaptor.firstValue).isEqualTo(context)
        assertThat(result).isEqualTo(expectedOutcome)
    }

    @ParameterizedTest
    @MethodSource("stateOutcomes")
    fun `M return state outcome W setEvaluationContextSuspend() {timeout with usable assignments}`(
        currentState: FlagsClientState,
        expectedOutcome: ContextUpdateOutcome,
        @StringForgery targetingKey: String
    ) = runTest {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val stubTimeoutError = mock<FlagsInitializationTimeoutException>()
        whenever(stubStateObservable.getCurrentState()).thenReturn(currentState)
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(stubTimeoutError)
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When
        val result = mockFlagsClient.setEvaluationContextSuspend(context)

        // Then
        verify(mockFlagsClient).setEvaluationContext(eq(context), any())
        assertThat(result).isEqualTo(expectedOutcome)
    }

    @Test
    fun `M return STALE W setEvaluationContextSuspend() {failed refresh with stale assignments}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) = runTest {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        whenever(stubStateObservable.getCurrentState()).thenReturn(FlagsClientState.Stale)
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(RuntimeException(errorMessage))
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When
        val result = mockFlagsClient.setEvaluationContextSuspend(context)

        // Then
        assertThat(result).isEqualTo(ContextUpdateOutcome.STALE)
    }

    @Test
    fun `M throw OpenFeatureError GeneralError W setEvaluationContextSuspend() {callback onFailure with message}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val contextCaptor = argumentCaptor<EvaluationContext>()
        val error = RuntimeException(errorMessage)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(error)
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage(errorMessage)

        // Verify the correct context was passed
        assertThat(contextCaptor.firstValue).isEqualTo(context)
    }

    @Test
    fun `M throw OpenFeatureError GeneralError W setEvaluationContextSuspend() {callback onFailure without message}`(
        @StringForgery targetingKey: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val contextCaptor = argumentCaptor<EvaluationContext>()
        val error = RuntimeException(null as String?)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(error)
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage("Unknown error: RuntimeException")

        // Verify the correct context was passed
        assertThat(contextCaptor.firstValue).isEqualTo(context)
    }

    @Test
    fun `M throw OpenFeatureError GeneralError with empty message W setEvaluationContextSuspend()`(
        @StringForgery targetingKey: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val contextCaptor = argumentCaptor<EvaluationContext>()
        val error = RuntimeException(null as String?)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(error)
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage("Unknown error: RuntimeException")

        // Verify the correct context was passed
        assertThat(contextCaptor.firstValue).isEqualTo(context)
    }

    @Test
    fun `M throw OpenFeatureError GeneralError W setEvaluationContextSuspend() {custom exception}`(
        @StringForgery targetingKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val contextCaptor = argumentCaptor<EvaluationContext>()
        val error = IllegalStateException(errorMessage)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(error)
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When / Then
        assertThatThrownBy {
            runBlocking {
                mockFlagsClient.setEvaluationContextSuspend(context)
            }
        }
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage(errorMessage)

        // Verify the correct context was passed
        assertThat(contextCaptor.firstValue).isEqualTo(context)
    }

    @Test
    fun `M pass correct context W setEvaluationContextSuspend() {with attributes}`(
        @StringForgery targetingKey: String,
        @StringForgery key1: String,
        @StringForgery value1: String,
        @StringForgery key2: String,
        @StringForgery value2: String
    ) = runTest {
        // Given
        val attributes = mapOf(
            key1 to value1,
            key2 to value2
        )
        val context = EvaluationContext(
            targetingKey = targetingKey,
            attributes = attributes
        )
        val contextCaptor = argumentCaptor<EvaluationContext>()
        whenever(stubStateObservable.getCurrentState()).thenReturn(FlagsClientState.Ready)

        doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onSuccess()
        }.whenever(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())

        // When
        mockFlagsClient.setEvaluationContextSuspend(context)

        // Then - verify the correct context and attributes were passed
        verify(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())
        assertThat(contextCaptor.firstValue).isEqualTo(context)
    }

    @Test
    fun `M throw CancellationException W setEvaluationContextSuspend() {callback onFailure superseded}`(
        @StringForgery targetingKey: String
    ) {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        val stubError = mock<FlagsContextSupersededException>()
        doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onFailure(stubError)
            Unit
        }.whenever(mockFlagsClient).setEvaluationContext(eq(context), any())

        // When / Then
        assertThatThrownBy {
            runBlocking { mockFlagsClient.setEvaluationContextSuspend(context) }
        }.isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `M ignore callback W setEvaluationContextSuspend() {coroutine cancelled}`(
        @StringForgery targetingKey: String
    ) = runTest {
        // Given
        val context = EvaluationContext(targetingKey = targetingKey)
        lateinit var callback: EvaluationContextCallback
        var completed = false
        whenever(mockFlagsClient.setEvaluationContext(eq(context), any())).doAnswer { invocation ->
            callback = invocation.getArgument(1)
        }
        val update = launch {
            mockFlagsClient.setEvaluationContextSuspend(context)
            completed = true
        }
        testScheduler.runCurrent()

        // When
        update.cancel()
        callback.onSuccess()
        testScheduler.runCurrent()

        // Then
        assertThat(update.isCancelled).isTrue()
        assertThat(completed).isFalse()
    }

    companion object {
        @JvmStatic
        fun stateOutcomes() = listOf(
            Arguments.of(FlagsClientState.Ready, ContextUpdateOutcome.READY),
            Arguments.of(FlagsClientState.Stale, ContextUpdateOutcome.STALE)
        )
    }
}

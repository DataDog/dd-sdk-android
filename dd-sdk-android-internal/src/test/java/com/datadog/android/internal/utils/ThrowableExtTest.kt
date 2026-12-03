/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.utils

import com.datadog.android.internal.forge.Configurator
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import java.io.PrintWriter
import java.lang.RuntimeException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(Configurator::class)
internal class ThrowableExtTest {

    @Forgery
    lateinit var fakeThrowable: Throwable

    @Test
    fun `M return stack trace W loggableStackTrace() {simple exception}`() {
        // Given
        val stack = fakeThrowable.stackTrace

        // When
        val result = fakeThrowable.loggableStackTrace()

        // Then
        val lines = result.lines()
        assertThat(lines.first()).contains(fakeThrowable.message)
        stack.forEachIndexed { i, frame ->
            assertThat(lines[i + 1])
                .contains(frame.className)
                .contains(frame.methodName)
        }
    }

    @Test
    fun `M return stack trace W loggableStackTrace() {nested exception}`(
        @StringForgery message: String
    ) {
        // Given
        val topThrowable = RuntimeException(message, fakeThrowable)
        val topStack = topThrowable.stackTrace
        val stack = fakeThrowable.stackTrace

        // When
        val result = topThrowable.loggableStackTrace()

        // Then
        val lines = result.lines()
        assertThat(lines.first()).contains(message)
        topStack.forEachIndexed { i, frame ->
            assertThat(lines[i + 1])
                .contains(frame.className)
                .contains(frame.methodName)
        }

        val offset = topStack.size + 1
        assertThat(lines[offset])
            .contains("Caused by")
            .contains(fakeThrowable.message)
        stack.forEachIndexed { i, frame ->
            // When the "Caused by …" stacktrace has common frames with the previous one,
            // those are not displayed and replaced with "… n more"
            // In this test, there are at least 8 non-common frames between the fakeThrowable
            // and topThrowable
            if (i < 8) {
                assertThat(lines[i + offset + 1])
                    .contains(frame.className)
                    .contains(frame.methodName)
            }
        }
    }

    @Test
    fun `M return raw stack frames W loggableStackTrace() {printStackTrace throws before writing}`(
        @StringForgery message: String
    ) {
        // Given
        val throwable = object : Throwable("boom") {
            override fun printStackTrace(s: PrintWriter) {
                error(message)
            }
        }

        // When
        val result = throwable.loggableStackTrace()

        // Then
        assertThat(result).isEqualTo(throwable.stackTrace.loggableStackTrace())
    }

    @Test
    fun `M return partial output W loggableStackTrace() {printStackTrace throws after writing}`(
        @StringForgery fakePartial: String
    ) {
        // Given
        val throwable = object : Throwable("boom") {
            override fun printStackTrace(s: PrintWriter) {
                s.print(fakePartial)
                error("forced failure")
            }
        }

        // When
        val result = throwable.loggableStackTrace()

        // Then
        assertThat(result).isEqualTo(fakePartial)
    }

    @Test
    fun `M return message W loggableMessage()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val throwable = RuntimeException(fakeMessage)

        // When
        val result = throwable.loggableMessage()

        // Then
        assertThat(result).isEqualTo(fakeMessage)
    }

    @Test
    fun `M return null W loggableMessage() {getMessage throws}`() {
        // Given
        val throwable = object : Throwable() {
            override val message: String
                get() = error("boom")
        }

        // When
        val result = throwable.loggableMessage()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return true W isOrIsCausedByOutOfMemoryError() {direct OutOfMemoryError}`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val throwable: Throwable = OutOfMemoryError(fakeMessage)

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isTrue()
    }

    @Test
    fun `M return true W isOrIsCausedByOutOfMemoryError() {wrapped OutOfMemoryError}`(
        @StringForgery fakeOuterMessage: String,
        @StringForgery fakeMiddleMessage: String,
        @StringForgery fakeInnerMessage: String
    ) {
        // Given
        val throwable: Throwable = IllegalStateException(
            fakeOuterMessage,
            RuntimeException(fakeMiddleMessage, OutOfMemoryError(fakeInnerMessage))
        )

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isTrue()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {non-OOM throwable}`(
        @StringForgery fakeOuterMessage: String,
        @StringForgery fakeInnerMessage: String
    ) {
        // Given
        val throwable: Throwable = IllegalStateException(
            fakeOuterMessage,
            IllegalArgumentException(fakeInnerMessage)
        )

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {cyclic cause chain}`(
        @StringForgery fakeFirstMessage: String,
        @StringForgery fakeSecondMessage: String
    ) {
        // Given
        val first = RuntimeException(fakeFirstMessage)
        val second = RuntimeException(fakeSecondMessage, first)
        first.initCause(second)

        // When / Then
        assertThat(first.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {null}`() {
        // Given
        val throwable: Throwable? = null

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {getCause throws}`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeCauseErrorMessage: String
    ) {
        // Given
        val throwable: Throwable = object : RuntimeException(fakeMessage) {
            override val cause: Throwable
                get() = error(fakeCauseErrorMessage)
        }

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {getCause throws AssertionError}`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeCauseErrorMessage: String
    ) {
        // Given
        val throwable: Throwable = object : RuntimeException(fakeMessage) {
            override val cause: Throwable
                get() = throw AssertionError(fakeCauseErrorMessage)
        }

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return false W isOrIsCausedByOutOfMemoryError() {getCause throws LinkageError}`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeCauseErrorMessage: String
    ) {
        // Given
        val throwable: Throwable = object : RuntimeException(fakeMessage) {
            override val cause: Throwable
                get() = throw NoSuchMethodError(fakeCauseErrorMessage)
        }

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isFalse()
    }

    @Test
    fun `M return true W isOrIsCausedByOutOfMemoryError() {direct OOM whose getCause throws}`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeCauseErrorMessage: String
    ) {
        // Given
        val throwable: Throwable = object : OutOfMemoryError(fakeMessage) {
            override val cause: Throwable
                get() = error(fakeCauseErrorMessage)
        }

        // When / Then
        assertThat(throwable.isOrIsCausedByOutOfMemoryError()).isTrue()
    }
}

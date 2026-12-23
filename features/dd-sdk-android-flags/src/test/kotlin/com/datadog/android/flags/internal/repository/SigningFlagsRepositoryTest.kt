/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.repository

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.signing.ResponseSigningConfiguration
import com.datadog.android.flags.internal.signing.ResponseSigningState
import com.datadog.android.flags.internal.signing.VerifiedResponse
import com.datadog.android.flags.model.EvaluationContext
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExtendWith(ForgeExtension::class)
internal class SigningFlagsRepositoryTest {

    @ParameterizedTest(name = "expired={0}")
    @ValueSource(booleans = [false, true])
    fun `M complete first flags only for a served response W installation completes {required}`(expired: Boolean) {
        // Given
        val signing = mock<ResponseSigningState>()
        whenever(signing.configuration) doReturn ResponseSigningConfiguration(ResponseSigningMode.REQUIRED)
        whenever(signing.lock) doReturn Any()
        whenever(signing.permits(any(), any(), any(), any())) doReturn true
        whenever(signing.expiryNow(any())) doReturn VERIFIED_AT
        // expireAfter 0 retires a response at once: its request is already past the limit.
        val expireAfter = if (expired) AgeLimit(0L) { NOW_ELAPSED_MS } else AgeLimit.NONE
        val repository = SigningFlagsRepository({ NoOpFlagsRepository() }, signing, { it.run() }, expireAfter)
        val firstFlags = mutableListOf<List<String>>()
        repository.firstFlags.whenComplete { firstFlags += it }
        val installation = repository.installSignedFlagsAndContext(
            EvaluationContext("subject"),
            mapOf(FLAG_KEY to mock<PrecomputedFlag>()),
            obfuscation = null,
            proof = proof(),
            observeFullEvaluationData = false
        )

        // When
        checkNotNull(installation).complete {}

        // Then
        assertThat(repository.isExpired()).isEqualTo(expired)
        if (expired) {
            assertThat(firstFlags).isEmpty()
        } else {
            assertThat(firstFlags).containsExactly(listOf(FLAG_KEY))
        }
    }

    @Test
    fun `M not restore older verified flags W restoreVerifiedFlags() { observe, later response without proof }`() {
        // Given
        val signing = mock<ResponseSigningState>()
        whenever(signing.configuration) doReturn ResponseSigningConfiguration(ResponseSigningMode.OBSERVE)
        whenever(signing.lock) doReturn Any()
        whenever(signing.currentScope()) doReturn "scope"
        whenever(signing.permits(any(), any(), any(), any())) doReturn true
        whenever(signing.expiryNow(any())) doReturn VERIFIED_AT
        val ordinary = mock<FlagsRepository>()
        whenever(ordinary.firstFlags) doReturn FirstFlagsLatch()
        whenever(ordinary.installFlagsAndContext(any(), any(), anyOrNull(), any(), anyOrNull())) doReturn
            FlagsInstallation { }
        val repository = SigningFlagsRepository({ ordinary }, signing, { it.run() }, AgeLimit.NONE)
        val context = EvaluationContext("subject")
        val verifiedFlags = mapOf(FLAG_KEY to mock<PrecomputedFlag>())
        val newerFlags = mapOf(FLAG_KEY to mock<PrecomputedFlag>())
        repository.installSignedFlagsAndContext(context, verifiedFlags, null, proof(), false, null)
        repository.installSignedFlagsAndContext(context, newerFlags, null, null, false, null)

        // When
        val restored = repository.restoreVerifiedFlags()

        // Then
        assertThat(restored).isNull()
        verify(ordinary, times(1))
            .installFlagsAndContext(any(), eq(verifiedFlags), anyOrNull(), any(), anyOrNull())
    }

    private fun proof() = VerifiedResponse(
        scope = "scope",
        verifiedAt = VERIFIED_AT,
        issuedAt = VERIFIED_AT,
        expiresAt = VERIFIED_AT + 300,
        responseHeaders = emptyMap(),
        anchorId = "anchor",
        verifiedEffectiveAt = VERIFIED_AT,
        verifiedElapsedMs = NOW_ELAPSED_MS
    )

    companion object {
        private const val FLAG_KEY = "flag"
        private const val VERIFIED_AT = 1_800_000_000L
        private const val NOW_ELAPSED_MS = 10_000L
    }
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.integration

import com.datadog.android.DatadogSite
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.FlagsContextSupersededException
import com.datadog.android.flags.FlagsExpiredException
import com.datadog.android.flags.FlagsInitializationTimeoutException
import com.datadog.android.flags.FlagsResponseSigningException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.OpenFeatureStatus
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.Named.named
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class ResponseSigningClientTest : ResponseSigningClientTestBase() {

    @ParameterizedTest(name = "{0}, application={1}")
    @MethodSource("modesAndApplications")
    fun `M evaluate real signed responses and cover bound headers W setEvaluationContext() {all modes}`(
        mode: ResponseSigningMode,
        applicationId: String?
    ) {
        // Given
        applicationId?.let { updateApp(it) }
        create(mode)
        // When
        fetch()
        // Then
        assertThat(critical()).isTrue()
        val request = requests.single()
        assertThat(request.header("dd-application-id")).isEqualTo(applicationId)
        assertThat(request.header("accept-signature") != null).isEqualTo(mode != ResponseSigningMode.OFF)
        // The signer covers each bound request header that it received, and the SDK requires that coverage.
        if (mode != ResponseSigningMode.OFF) assertThat(state()).isEqualTo(FlagsClientState.Ready)
        if (mode == ResponseSigningMode.REQUIRED) assertThat(store.operations).isZero()
    }

    @ParameterizedTest(name = "{0}, ignored={1}, listed={2}")
    @CsvSource(
        "OBSERVE, tag_load_failed, true, tag_load_failed",
        "REQUIRED, tag_load_failed, true, tag_load_failed",
        "OBSERVE, raw-edge-value-1234, true, unknown",
        "REQUIRED, raw-edge-value-1234, true, unknown",
        "REQUIRED, too_many_values, false,"
    )
    fun `M report only a covered and sanitized ignored reason W setEvaluationContext() {selection sent}`(
        mode: ResponseSigningMode,
        ignored: String,
        listed: Boolean,
        reason: String?
    ) {
        // Given a verified response with a DD-Flag-Selection-Ignored value, covered by the signature when listed
        flagSelectionTags = listOf("team:payments")
        flagSelectionIgnored = ignored
        listSelectionIgnored = listed
        create(mode)
        // When
        fetch()
        // Then the SDK never acts on an uncovered header, and logs carry only the sanitized reason
        assertThat(critical()).isTrue()
        if (reason == null) {
            assertThat(userMessages).noneMatch { it.contains("flagSelection was ignored") }
        } else {
            assertThat(userMessages)
                .contains("flagSelection was ignored by the server ($reason). Loaded the full flag configuration.")
        }
        if (reason != null && reason != ignored) assertThat(loggedText).isNotEmpty.noneMatch { it.contains(ignored) }
    }

    @ParameterizedTest
    @EnumSource(ResponseSigningMode::class)
    fun `M never send X-stream W setEvaluationContext() {all modes}`(mode: ResponseSigningMode) {
        // Given
        create(mode)
        // When
        repeat(2) { fetch("subject-$it") }
        // Then
        assertThat(requests).hasSize(2).allSatisfy {
            assertThat(it.headers.names().map { name -> name.lowercase() }).doesNotContain("x-stream")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("singleFetchCases")
    fun `M apply the signing policy W setEvaluationContext() {single response}`(case: FetchCase) {
        // Given
        case.endpoint?.let { endpoint = it }
        responseKind = case.kind
        create(case.mode)
        if (case.stopDuringFetch) beforeResponse = { stubCore.stopFeatures() }
        val failures = mutableListOf<Throwable>()
        // When
        fetch(callback = failureCallback(failures))
        // Then
        // A rejected 200 (for example, from an edge before credential publication) fails closed in REQUIRED and is
        // reported in OBSERVE.
        case.code?.let { code ->
            assertThat(signingEvents()).anyMatch { it["result"] == "unverified" && it["reason"] == code }
            assertThat(userMessages).anyMatch { it.startsWith("Flag response signing failed ($code): ") }
            assertThat(userMessages).noneMatch { it.contains("check your network connection") }
            if (case.mode == ResponseSigningMode.REQUIRED) {
                val failure = failures.single()
                assertThat(failure).isInstanceOf(FlagsResponseSigningException::class.java)
                assertThat((failure as FlagsResponseSigningException).reason.code).isEqualTo(code)
                assertThat(assertError()).isInstanceOf(FlagsResponseSigningException::class.java)
            } else {
                assertThat(failures).isEmpty()
            }
        }
        assertThat(critical()).isEqualTo(case.value)
        assertThat(requests).hasSize(case.requests)
        case.cancelledChecks?.let { assertThat(cancelledChecks).isEqualTo(it) }
        if (case.mode == ResponseSigningMode.OFF) assertThat(signingEvents()).isEmpty()
    }

    @Test
    fun `M freeze request context W setEvaluationContext() {caller mutates attributes}`() {
        // Given
        create(ResponseSigningMode.REQUIRED)
        val attributes = mutableMapOf("plan" to "before")
        // When
        testedClient.setEvaluationContext(EvaluationContext("subject", attributes), null)
        attributes["plan"] = "after"
        queue.removeFirst().run()
        // Then
        val body = Buffer().also { requests.single().body?.writeTo(it) }.readUtf8()
        assertThat(body).contains("before").doesNotContain("after")
    }

    @Test
    fun `M discard superseded responses W setEvaluationContext() {new context during fetch}`() {
        // Given
        create(ResponseSigningMode.REQUIRED)
        beforeResponse = {
            beforeResponse = {}
            setContext("new-subject")
        }
        // When
        fetch("old-subject")
        // Then
        assertThat(critical()).isFalse()
        queue.removeFirst().run()
        assertThat(critical()).isTrue()
    }

    @Test
    fun `M send the signed request W setEvaluationContext() {staging opt in}`() {
        // Given
        create(ResponseSigningMode.REQUIRED)
        // When
        repeat(2) { fetch("subject-$it") }
        // Then
        val nonces = requests.map {
            checkNotNull(Regex("nonce=\"([0-9a-f]{32})\"").find(it.header("accept-signature").orEmpty())).groupValues[1]
        }
        assertThat(nonces.distinct()).hasSize(2)
        requests.forEach {
            assertThat(it.headers.values("accept-signature")).hasSize(1)
            assertThat(it.headers.values("content-digest")).hasSize(1)
            assertThat(it.header("X-stream")).isNull()
            assertThat(it.headers.names().map { name -> name.lowercase() })
                .doesNotContain(PREFIX + "signature-version", PREFIX + "request-nonce", PREFIX + "signed-headers")
        }
    }

    @ParameterizedTest(name = "{0}, {1}")
    @CsvSource("US1_FED, OFF", "US1_FED, OBSERVE", "US2_FED, OFF", "US2_FED, OBSERVE", "STAGING, OFF")
    fun `M send today's requests W setEvaluationContext() {no signing endpoint, or OFF on staging}`(
        site: DatadogSite,
        mode: ResponseSigningMode
    ) {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(site = site)
        if (site != DatadogSite.STAGING) responseKind = "unsigned"
        fetched(null)
        val baseline = requests.removeAt(requests.lastIndex)
        create(mode)
        // When
        fetch()
        // Then
        val request = requests.removeAt(requests.lastIndex)
        assertThat(request.url).isEqualTo(baseline.url)
        assertThat(request.method).isEqualTo(baseline.method)
        assertThat(request.headers).isEqualTo(baseline.headers)
        assertThat(baseline.headers.names().map { it.lowercase() })
            .doesNotContain("x-stream", "accept-signature", "content-digest")
        // A signed proof on the response is ignored without opt in.
        assertThat(critical()).isTrue()
    }

    @ParameterizedTest(name = "{0}, test roots={1}")
    @CsvSource("STAGING, false", "US1_FED, true", "US2_FED, true")
    fun `M fail closed without a request W setEvaluationContext() {REQUIRED, custom endpoint or site not signed}`(
        site: DatadogSite,
        testRoots: Boolean
    ) {
        // Given the custom endpoint with the pinned production anchor, or a site without a signing endpoint
        fakeDatadogContext = fakeDatadogContext.copy(site = site)
        responseKind = "unsigned"
        create(ResponseSigningMode.REQUIRED, roots = if (testRoots) listOf(CanonicalResponseSigner.root) else null)
        val failures = mutableListOf<Throwable>()
        // When
        repeat(2) {
            setContext("subject-$it", failureCallback(failures))
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
        // Then
        assertThat(requests).isEmpty()
        assertThat(failures).hasSize(2).allSatisfy {
            assertThat(it).isInstanceOf(FlagsResponseSigningException::class.java).hasMessage(
                "Flag response signing failed (unsupported-site): Signing is not available on this Datadog site." +
                    " Use the default flags endpoint of the Datadog site. A custom or proxy flags endpoint cannot be" +
                    " verified."
            )
            assertSigningFailure(it, ResponseSigningFailureReason.UNSUPPORTED_SITE)
        }
        assertError()
        assertThat(critical()).isFalse()
        assertThat(store.operations).isZero()
        // The client logs the site error once, not once per fetch.
        assertThat(userMessages.count { it.contains("ResponseSigningMode.REQUIRED fails every flag fetch") })
            .isEqualTo(1)
    }

    @ParameterizedTest
    @EnumSource(ResponseSigningMode::class, names = ["OBSERVE", "REQUIRED"])
    fun `M accept every leaf under the root W setEvaluationContext() {rotation between fetches}`(
        mode: ResponseSigningMode
    ) {
        // Given
        create(mode)
        val generations = listOf(
            CanonicalResponseSigner.DEFAULT_CREDENTIAL,
            CanonicalResponseSigner.ROTATED_CREDENTIAL,
            CanonicalResponseSigner.DEFAULT_CREDENTIAL
        )
        assertThat(generations.map { CanonicalResponseSigner.leafCertificate(it) }.distinct()).hasSize(2)
        // When
        val results = generations.mapIndexed { index, generation ->
            credentialName = generation
            observeFullEvaluationData = index % 2 == 1
            fetch("subject-$index")
            testedClient.resolve("critical-demo", false)
        }
        // Then
        assertThat(results).allSatisfy { assertThat(it.value).isTrue() }
        assertThat(results.map { it.flagMetadata["__dd_observe_full_evaluation_data"] })
            .containsExactly(false, true, false)
        assertThat(signingEvents()).noneMatch { it["result"] == "unverified" }
    }

    @Test
    fun `M retain configured anchor W setEvaluationContext() {caller clears original list}`() {
        // Given
        val roots = mutableListOf(CanonicalResponseSigner.root)
        create(ResponseSigningMode.REQUIRED, roots)
        roots.clear()
        // When
        fetch()
        // Then
        assertThat(critical()).isTrue()
    }

    @ParameterizedTest
    @EnumSource(ResponseSigningMode::class)
    fun `M not read the core context W build()`(mode: ResponseSigningMode) {
        // When
        create(mode.takeUnless { it == ResponseSigningMode.OFF })
        // Then
        // The read waits for the core context executor. With signing, the first fetch reads the site on the worker.
        assertThat(buildContextReads).isZero()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rumCases")
    fun `M keep verified flags W resolveBooleanValue() {RUM context changes}`(case: RumCase) {
        // Given
        case.initialApplicationId?.let { updateApp(it) }
        fetched(ResponseSigningMode.REQUIRED)
        assertThat(requests.single().header("dd-application-id")).isEqualTo(case.initialApplicationId)
        // When
        case.change(this)
        // Then
        assertThat(critical()).isTrue()
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        if (case.refresh) {
            fetch()
            assertThat(requests.last().header("dd-application-id")).isEqualTo(case.refreshedApplicationId)
            assertThat(critical()).isTrue()
        } else {
            assertThat(requests).hasSize(1)
        }
    }

    @Test
    fun `M keep the response W setEvaluationContext() {RUM app changes during fetch}`() {
        // Given
        updateApp("application-a")
        create(ResponseSigningMode.REQUIRED)
        beforeResponse = {
            beforeResponse = {}
            updateApp("application-b")
        }
        // When
        fetch()
        // Then the signature still covers the application ID that the request sent.
        assertThat(requests.single().header("dd-application-id")).isEqualTo("application-a")
        assertThat(critical()).isTrue()
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        fetch()
        assertThat(critical()).isTrue()
        assertThat(requests.last().header("dd-application-id")).isEqualTo("application-b")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readCases")
    fun `M apply the read policy W resolveBooleanValue() {after one verified fetch}`(case: ReadCase) {
        // Given
        fetched(case.mode, case.expireVerifiedFlags, case.expireAfterMs)
        // When
        case.action(this)
        val actual = critical()
        // Then
        assertThat(actual).isEqualTo(case.value)
        case.state?.let { assertThat(state()).isInstanceOf(it) }
        if (case.mode == ResponseSigningMode.REQUIRED) assertThat(store.operations).isZero()
    }

    @ParameterizedTest(name = "expireVerifiedFlags={0}, refresh pending={1}")
    @CsvSource("false, false", "true, false", "false, true", "true, true")
    fun `M apply the expiry policy, then recover W proof expires {required}`(
        expireVerifiedFlags: Boolean,
        refreshPending: Boolean
    ) {
        // Given
        fetched(ResponseSigningMode.REQUIRED, expireVerifiedFlags)
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        if (refreshPending) setContext()
        if (refreshPending) assertThat(state()).isEqualTo(FlagsClientState.Reconciling)
        // When
        advanceClock(PROOF_WINDOW_SECONDS)
        // Then the default keeps the verified flags as Stale; the strict policy returns defaults
        assertExpiredState(expireVerifiedFlags)
        if (expireVerifiedFlags) assertThat(assertError()).hasMessageContaining("expired")
        assertThat(critical()).isEqualTo(!expireVerifiedFlags)
        // When a new verified response arrives, from the pending refresh or from a new fetch
        signedAt = now
        if (refreshPending) queue.removeFirst().run() else fetch()
        // Then
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        assertThat(critical()).isTrue()
        // When the app restarts
        stubCore.stopFeatures()
        create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = expireVerifiedFlags)
        // Then
        assertThat(critical()).isFalse()
        assertThat(store.operations).isZero()
    }

    @Test
    fun `M go to error and return defaults W expireAfter passes after the request {required}`() {
        // Given
        fetched(ResponseSigningMode.REQUIRED, expireAfterMs = TEN_MINUTES_MS)
        advanceClock(PROOF_WINDOW_SECONDS)
        assertThat(state()).isEqualTo(FlagsClientState.Stale)
        // When
        advanceClock(TEN_MINUTES_MS / 1000 - PROOF_WINDOW_SECONDS - 1)
        // Then
        assertThat(state()).isEqualTo(FlagsClientState.Stale)
        assertThat(critical()).isTrue()
        // When
        advanceClock(1)
        // Then
        assertThat(assertError()).isInstanceOf(FlagsExpiredException::class.java)
        assertThat(critical()).isFalse()
        assertThat(userMessages).anyMatch { it.contains("The flags expired") }
        // When a new verified response arrives
        signedAt = now
        fetch()
        // Then
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        assertThat(critical()).isTrue()
    }

    @ParameterizedTest(name = "mode={0}")
    @EnumSource(ResponseSigningMode::class, names = ["REQUIRED"])
    @NullSource
    fun `M go to error without Stale W expireAfter passes {shorter than the proof window}`(mode: ResponseSigningMode?) {
        // Given
        fetched(mode, expireAfterMs = 60_000L)
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        assertThat(critical()).isTrue()
        val states = recordStates()
        states.clear()
        // When
        advanceClock(60)
        // Then
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat((state() as FlagsClientState.Error).error).isInstanceOf(FlagsExpiredException::class.java)
        assertThat(critical()).isFalse()
    }

    @Test
    fun `M ignore cached flags older than expireAfter W restart {signing off}`() {
        // Given flags stored 120 s before a restart
        fetched(null, expireAfterMs = 60_000L)
        stubCore.stopFeatures()
        now += 120
        // When
        create(null, expireAfterMs = 60_000L)
        // Then
        assertThat(critical()).isFalse()
        // When the limit is larger than the age
        stubCore.stopFeatures()
        create(null, expireAfterMs = 600_000L)
        // Then
        assertThat(critical()).isTrue()
    }

    @ParameterizedTest(name = "expireVerifiedFlags={0}, from Stale={1}, by read={2}")
    @MethodSource("expiryCases")
    fun `M apply expiry W proof expires {required}`(expireVerifiedFlags: Boolean, fromStale: Boolean, byRead: Boolean) {
        // Given
        fetched(ResponseSigningMode.REQUIRED, expireVerifiedFlags)
        if (fromStale) {
            // A rejected refresh keeps the still-valid verified flags and reports Stale.
            responseKind = "unsigned"
            fetch()
            assertThat(state()).isEqualTo(FlagsClientState.Stale)
        }
        val states = recordStates()
        states.clear()
        // When
        if (byRead) now += PROOF_WINDOW_SECONDS else advanceClock(PROOF_WINDOW_SECONDS)
        val value = critical()
        // Then
        if (expireVerifiedFlags) {
            assertError()
            assertThat(states.filterIsInstance<FlagsClientState.Error>()).hasSize(1)
        } else {
            assertThat(state()).isEqualTo(FlagsClientState.Stale)
            assertThat(states.filterIsInstance<FlagsClientState.Error>()).isEmpty()
        }
        assertThat(value).isEqualTo(!expireVerifiedFlags)
        // The timer that fires after a read-time change does not send a second event.
        val events = states.size
        scheduledExecutors.toList().forEach { it.runDueTasks() }
        assertThat(states).hasSize(events)
    }

    @ParameterizedTest(name = "mode={0}, expireVerifiedFlags={1}, expireAfterMs={2}")
    @CsvSource("REQUIRED, false, , 300", "REQUIRED, true, , 300", ", false, 300000, 301")
    fun `M change no state W proof or expireAfter passes after the feature stops`(
        mode: ResponseSigningMode?,
        expireVerifiedFlags: Boolean,
        expireAfterMs: Long?,
        seconds: Long
    ) {
        // Given
        fetched(mode, expireVerifiedFlags, expireAfterMs)
        val states = recordStates()
        // When
        stubCore.stopFeatures()
        advanceClock(seconds)
        // Then: the listener got only the current state when it was added.
        assertThat(states).containsExactly(FlagsClientState.Ready)
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
    }

    @ParameterizedTest(name = "expireVerifiedFlags={0}")
    @ValueSource(booleans = [false, true])
    fun `M handle a backward clock step W resolveBooleanValue() {required}`(expireVerifiedFlags: Boolean) {
        // Given
        fetched(ResponseSigningMode.REQUIRED, expireVerifiedFlags)
        val verifiedAt = now
        // When the clock steps back 30 s
        now = verifiedAt - CLOCK_STEP_ALLOWANCE_SECONDS
        // Then
        assertThat(critical()).isTrue()
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        // When the clock steps back 31 s
        now = verifiedAt - CLOCK_STEP_ALLOWANCE_SECONDS - 1
        val value = critical()
        // Then
        assertThat(value).isEqualTo(!expireVerifiedFlags)
        assertExpiredState(expireVerifiedFlags)
        // When the clock returns into the proof window
        now = verifiedAt + 1
        // Then
        assertThat(critical()).isTrue()
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
    }

    @ParameterizedTest(name = "expireVerifiedFlags={0}")
    @ValueSource(booleans = [false, true])
    fun `M keep the refresh result W clock returns {required, refresh failed during clock step}`(
        expireVerifiedFlags: Boolean
    ) {
        // Given
        fetched(ResponseSigningMode.REQUIRED, expireVerifiedFlags)
        val verifiedAt = now
        setContext()
        now = verifiedAt - CLOCK_STEP_ALLOWANCE_SECONDS - 1
        critical()
        assertExpiredState(expireVerifiedFlags)
        responseKind = "403"
        queue.removeFirst().run()
        val afterFailure = state()
        if (expireVerifiedFlags) assertThat(afterFailure).isInstanceOf(FlagsClientState.Error::class.java)
        // When the clock returns into the proof window
        now = verifiedAt + 1
        val value = critical()
        // Then: no request is pending, so the client does not return to Reconciling.
        assertThat(state()).isNotEqualTo(FlagsClientState.Reconciling)
        assertThat(afterFailure).isNotEqualTo(FlagsClientState.Reconciling)
        // The strict policy reports the readable verified flags as Stale.
        if (expireVerifiedFlags) {
            assertThat(value).isTrue()
            assertThat(state()).isEqualTo(FlagsClientState.Stale)
        }
    }

    @ParameterizedTest(name = "seconds left={0}")
    @ValueSource(longs = [PROOF_WINDOW_SECONDS, 10L])
    fun `M go Stale at the original elapsed deadline W wall clock stepped back {required}`(secondsLeft: Long) {
        // Given a response verified with secondsLeft left in its proof window
        signedAt = now - PROOF_WINDOW_SECONDS + secondsLeft
        fetched(ResponseSigningMode.REQUIRED)
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        // When the wall clock steps back 20 s, inside the step allowance
        now -= 20
        elapsedShift += 20
        advanceClock(secondsLeft - 1)
        // Then
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        // When the elapsed time reaches the deadline, before the wall clock reaches expires-at
        advanceClock(1)
        // Then the step back does not extend the proof
        assertThat(state()).isEqualTo(FlagsClientState.Stale)
    }

    @ParameterizedTest(name = "expireVerifiedFlags={0}, expires at elapsed read {1}")
    @CsvSource("false, 2", "true, 2", "true, 3")
    fun `M never report Ready W proof expires around installation {required}`(expireVerifiedFlags: Boolean, read: Int) {
        // Given a response with 1 s left, and a clock that passes expires-at before (read 2) or after (read 3) the
        // repository admits the proof
        signedAt = now - PROOF_WINDOW_SECONDS + 1
        stepAfterVerification = 2
        stepAtElapsedRead = read
        create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = expireVerifiedFlags)
        val states = recordStates()
        val failures = mutableListOf<Throwable>()
        // When
        fetch(callback = failureCallback(failures))
        // Then the default installs as Stale and keeps the flags; the strict policy never reports Ready or Stale
        assertThat(stepAfterVerification).isNull()
        if (expireVerifiedFlags) {
            assertThat(states).noneMatch { it == FlagsClientState.Ready || it == FlagsClientState.Stale }
            assertSigningFailure(assertError(), ResponseSigningFailureReason.EXPIRED_PROOF)
            assertSigningFailure(failures.single(), ResponseSigningFailureReason.EXPIRED_PROOF)
        } else {
            assertThat(states).doesNotContain(FlagsClientState.Ready)
            assertThat(state()).isEqualTo(FlagsClientState.Stale)
        }
        assertThat(critical()).isEqualTo(!expireVerifiedFlags)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("expiredAtVerificationCases")
    fun `M fail with expired-proof W setEvaluationContext() {required, proof expired at verification}`(
        given: Step,
        expireVerifiedFlags: Boolean,
        buildFloor: Long
    ) {
        // Given
        given(this)
        create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = expireVerifiedFlags, buildFloor = buildFloor)
        val failures = mutableListOf<Throwable>()
        // When
        fetch(callback = failureCallback(failures))
        // Then
        assertThat(stepAfterVerification).isNull()
        assertSigningFailure(failures.single(), ResponseSigningFailureReason.EXPIRED_PROOF)
        assertSigningFailure(assertError(), ResponseSigningFailureReason.EXPIRED_PROOF)
        assertThat(critical()).isFalse()
    }

    @Test
    fun `M keep Ready W previous proof timer fires during installation {required}`() {
        // Given
        fetched(ResponseSigningMode.REQUIRED)
        advanceClock(PROOF_WINDOW_SECONDS - 10)
        signedAt = now
        var armed = false
        var stepped = false
        testedClient.state.addListener(object : FlagsStateListener {
            override fun onStateChanged(newState: FlagsClientState) {
                if (armed && newState == FlagsClientState.Ready && !stepped) {
                    stepped = true
                    advanceClock(20)
                }
            }
        })
        armed = true
        // When the refresh installs, and the previous proof's timer fires before Ready is delivered
        fetch()
        // Then
        assertThat(stepped).isTrue()
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
    }

    @ParameterizedTest(name = "proof expired={0}")
    @ValueSource(booleans = [false, true])
    fun `M keep the latest usable flags W unsigned observation, then error {observe}`(proofExpired: Boolean) {
        // Given: verified flags, then a newer unsigned observation for the same context
        fetched(ResponseSigningMode.OBSERVE)
        responseKind = "unsigned-false"
        fetch()
        assertThat(critical(defaultValue = true)).isFalse()
        // When the verified proof expires or not, and a refresh fails
        if (proofExpired) advanceClock(PROOF_WINDOW_SECONDS)
        responseKind = "403"
        fetch()
        // Then the verified fallback stays while its proof is valid; the expired verified flags do not come back
        assertThat(critical(defaultValue = proofExpired)).isEqualTo(!proofExpired)
    }

    @Test
    fun `M complete as superseded W setEvaluationContext() {newer context before admission}`() {
        // Given
        create(ResponseSigningMode.REQUIRED)
        val failuresA = mutableListOf<Throwable>()
        val failuresB = mutableListOf<Throwable>()
        setContext("subject-a", failureCallback(failuresA))
        setContext("subject-b", failureCallback(failuresB))
        // When
        queue.removeFirst().run()
        queue.removeFirst().run()
        // Then
        assertThat(failuresA.single()).isInstanceOf(FlagsContextSupersededException::class.java)
        assertThat(failuresB).isEmpty()
        assertThat(critical()).isTrue()
    }

    @ParameterizedTest(name = "superseded fetches completed={0}")
    @ValueSource(ints = [0, 1])
    fun `M apply the initialization timeout W setEvaluationContext() {newer context while pending}`(completed: Int) {
        // Given
        create(ResponseSigningMode.REQUIRED)
        setContext("subject-a")
        setContext("subject-b")
        repeat(completed) { queue.removeFirst().run() }
        // When
        advanceClock(INITIALIZATION_TIMEOUT_SECONDS + 1)
        // Then
        assertThat(assertError()).isInstanceOf(FlagsInitializationTimeoutException::class.java)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("supersededDeadlineCases")
    fun `M ignore the superseded deadline W later context {required, replacement succeeded}`(
        install: Step,
        pendingFirstFetch: Boolean
    ) {
        // Given
        create(ResponseSigningMode.REQUIRED)
        val failures = mutableListOf<Throwable>()
        setContext("subject-a", failureCallback(failures))
        setContext("subject-b")
        install(this)
        assertThat(state()).isEqualTo(FlagsClientState.Ready)
        setContext("subject-c")
        // When the first request's deadline passes
        advanceClock(INITIALIZATION_TIMEOUT_SECONDS + 1)
        // Then
        assertThat(state()).isEqualTo(FlagsClientState.Reconciling)
        if (pendingFirstFetch) {
            assertThat(failures).isEmpty()
            queue.removeFirst().run()
        }
        assertThat(failures.single()).isInstanceOf(FlagsContextSupersededException::class.java)
    }

    @Test
    fun `M send the bounded event W setEvaluationContext() {OBSERVE verified and unverified}`() {
        // Given
        create(ResponseSigningMode.OBSERVE)
        // When
        fetch("subject-1")
        responseKind = "unsigned"
        repeat(2) { fetch("subject-$it-unsigned") }
        // Then: each outcome has its own message identity; the RUM handler deduplicates identical ones per session.
        assertThat(stubCore.telemetryEventsWritten().map { it.message }.filter { it.startsWith("flags.") }.distinct())
            .containsExactlyInAnyOrder(
                "flags.response_signing observe verified",
                "flags.response_signing observe unverified missing-proof"
            )
        assertThat(signingEvents()).allSatisfy {
            assertThat(it.keys).isSubsetOf(
                "mode", "result", "reason", "rule", "signing_skipped", "sdk_version", "site", "anchors", "anchor"
            )
            assertThat(it["mode"]).isEqualTo("observe")
            assertThat(it["anchors"] as? String).startsWith("profiles=(\"feature-flags-v1\"), anchors=(:")
        }
        assertThat(signingEvents().map { it["result"] to it["reason"] }.distinct())
            .containsExactlyInAnyOrder("verified" to null, "unverified" to "missing-proof")
        // Only a verified response names the anchor that validated its chain, and it is one of the sent anchors.
        signingEvents().forEach { event ->
            val anchor = event["anchor"] as? String
            if (event["result"] == "verified") {
                assertThat(event["anchors"] as? String).contains(":$anchor:")
            } else {
                assertThat(anchor).isNull()
            }
        }
    }

    @Test
    fun `M report proof expiry W OpenFeatureAPI {required, expireVerifiedFlags, context set pending}`() = runTest {
        // Given
        create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = true)
        withOpenFeature { openFeature ->
            val initialize = openFeature.initialize()
            queue.removeFirst().run()
            initialize.join()
            val contextSet = openFeature.setContext("other-subject")
            // When the proof expires while the context update is pending
            advanceClock(PROOF_WINDOW_SECONDS)
            // Then
            assertThat(openFeature.errorEvents.single().error.message)
                .startsWith("Flag response signing failed (expired-proof)")
            assertThat(OpenFeatureAPI.getStatus()).isInstanceOf(OpenFeatureStatus.Error::class.java)
            signedAt = now
            queue.removeFirst().run()
            contextSet.join()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["unsigned", "403"])
    fun `M report each failure once W OpenFeatureAPI {required, initialize and context set fail}`(kind: String) =
        runTest {
            // Given
            create(ResponseSigningMode.REQUIRED)
            responseKind = kind
            withOpenFeature { openFeature ->
                // When
                val initialize = openFeature.initialize()
                queue.removeFirst().run()
                initialize.join()
                val initializeCounts = openFeature.errorStatuses.size to openFeature.errorEvents.size
                val contextSet = openFeature.setContext("other-subject")
                queue.removeFirst().run()
                contextSet.join()
                // Then: each failure is one provider event, which sets the Error status once.
                assertThat(initializeCounts).isEqualTo(1 to 1)
                assertThat(openFeature.errorStatuses.size to openFeature.errorEvents.size).isEqualTo(2 to 2)
                assertThat(OpenFeatureAPI.getStatus()).isInstanceOf(OpenFeatureStatus.Error::class.java)
                if (kind == "unsigned") {
                    assertThat(openFeature.errorStatuses).allSatisfy {
                        assertThat(it.error.message).startsWith("Flag response signing failed (missing-proof)")
                    }
                }
            }
        }

    @Test
    fun `M report installation expiry once W OpenFeatureAPI {required, expireVerifiedFlags}`() = runTest {
        // Given a response with 1 s left, and a clock that passes expires-at after the repository admits the proof
        signedAt = now - PROOF_WINDOW_SECONDS + 1
        stepAfterVerification = 2
        stepAtElapsedRead = 3
        create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = true)
        withOpenFeature { openFeature ->
            // When
            val initialize = openFeature.initialize()
            queue.removeFirst().run()
            initialize.join()
            // Then
            assertThat(stepAfterVerification).isNull()
            assertThat(openFeature.errorEvents.single().error.message)
                .startsWith("Flag response signing failed (expired-proof)")
            assertThat(openFeature.errorStatuses).hasSize(1)
            assertThat(OpenFeatureAPI.getStatus()).isInstanceOf(OpenFeatureStatus.Error::class.java)
        }
    }

    @Test
    fun `M keep the expiry status W OpenFeatureAPI {required, expireVerifiedFlags, success callback delayed}`() =
        runTest {
            // Given
            create(ResponseSigningMode.REQUIRED, expireVerifiedFlags = true)
            holdCallbacks = true
            withOpenFeature { openFeature ->
                val initialize = openFeature.initialize()
                queue.removeFirst().run()
                assertThat(state()).isEqualTo(FlagsClientState.Ready)
                // When the proof expires before the success callback runs
                advanceClock(PROOF_WINDOW_SECONDS)
                holdCallbacks = false
                while (callbackQueue.isNotEmpty()) callbackQueue.removeFirst().run()
                initialize.join()
                // Then OpenFeature keeps the expiry, not the delayed Ready
                assertExpiredState(expireVerifiedFlags = true)
                assertThat(OpenFeatureAPI.getStatus()).isInstanceOf(OpenFeatureStatus.Error::class.java)
            }
        }

    companion object {
        private const val HTTP_ENDPOINT = "http://flags.example.test/assignments"
        private const val FLOOR = RELEASE_BUILD_FLOOR
        private val OBSERVE = ResponseSigningMode.OBSERVE
        private val REQUIRED = ResponseSigningMode.REQUIRED
        private val ERROR = FlagsClientState.Error::class.java
        private val STALE = FlagsClientState.Stale::class.java
        private val READY = FlagsClientState.Ready::class.java

        @JvmStatic
        fun modesAndApplications(): List<Arguments> = ResponseSigningMode.values().flatMap { mode ->
            listOf(null, "app-1").map { Arguments.of(mode, it) }
        }

        @JvmStatic
        fun singleFetchCases(): List<FetchCase> = listOf(
            FetchCase("OBSERVE, tampered", OBSERVE, "tampered", value = true, code = "invalid-signature"),
            FetchCase("REQUIRED, tampered", REQUIRED, "tampered", value = false, code = "invalid-signature"),
            FetchCase("OBSERVE, unsigned", OBSERVE, "unsigned", value = true, code = "missing-proof"),
            FetchCase("REQUIRED, unsigned", REQUIRED, "unsigned", value = false, code = "missing-proof"),
            FetchCase("OBSERVE, redirect from a custom transport", OBSERVE, "redirect", value = false),
            FetchCase("REQUIRED, redirect from a custom transport", REQUIRED, "redirect", value = false),
            FetchCase("OBSERVE, 403 with signed headers", OBSERVE, "403", value = false),
            FetchCase("REQUIRED, 403 with signed headers", REQUIRED, "403", value = false),
            FetchCase("OBSERVE, changed emitted token", OBSERVE, "emitted-token", value = true),
            FetchCase("REQUIRED, changed emitted token", REQUIRED, "emitted-token", value = false),
            FetchCase("OBSERVE, HTTP endpoint", OBSERVE, "unsigned", value = true, endpoint = HTTP_ENDPOINT),
            FetchCase("REQUIRED, HTTP endpoint", REQUIRED, "unsigned", false, requests = 0, endpoint = HTTP_ENDPOINT),
            FetchCase("OBSERVE, cancelled after verification", OBSERVE, "cancelled", false, cancelledChecks = 2),
            FetchCase("REQUIRED, cancelled after verification", REQUIRED, "cancelled", false, cancelledChecks = 2),
            FetchCase("REQUIRED, feature stops during fetch", REQUIRED, "valid", false, stopDuringFetch = true),
            FetchCase("OFF, unsigned, no signing telemetry", ResponseSigningMode.OFF, "unsigned", value = true)
        )

        @JvmStatic
        fun readCases(): List<ReadCase> = listOf(
            ReadCase("REQUIRED, expireVerifiedFlags, proof expires before a read", REQUIRED, true, null, false, ERROR) {
                now += PROOF_WINDOW_SECONDS
            },
            ReadCase("REQUIRED, proof expired long ago, no expireAfter", REQUIRED, false, null, true, STALE) {
                advanceClock(PROOF_WINDOW_SECONDS + THIRTY_DAYS_SECONDS)
            },
            ReadCase("OFF, expireVerifiedFlags outside required", ResponseSigningMode.OFF, true, null, true, READY) {
                advanceClock(PROOF_WINDOW_SECONDS)
            },
            ReadCase("OBSERVE, expireVerifiedFlags outside required", OBSERVE, true, null, true, READY) {
                advanceClock(PROOF_WINDOW_SECONDS)
            },
            ReadCase("REQUIRED, expireAfter passes before the timer", REQUIRED, false, TEN_MINUTES_MS, false, ERROR) {
                now += TEN_MINUTES_MS / 1000
            },
            ReadCase("REQUIRED, expireVerifiedFlags, clock stepped back 20 s", REQUIRED, true, null, false, ERROR) {
                now -= 20
                elapsedShift += 20 + PROOF_WINDOW_SECONDS
            },
            ReadCase("OBSERVE, refresh in flight", OBSERVE, false, null, true, null) { setContext() },
            ReadCase("REQUIRED, new client cannot load persistence", REQUIRED, false, null, false, null) {
                create(REQUIRED)
            },
            ReadCase("REQUIRED, expireVerifiedFlags, clock back after expiry", REQUIRED, true, null, false, ERROR) {
                advanceClock(PROOF_WINDOW_SECONDS)
                assertError()
                now -= PROOF_WINDOW_SECONDS / 2
            },
            ReadCase("REQUIRED, expireVerifiedFlags, expiry in Error, clock back", REQUIRED, true, null, false, null) {
                responseKind = "tampered"
                fetch("other")
                assertError()
                advanceClock(PROOF_WINDOW_SECONDS)
                now -= PROOF_WINDOW_SECONDS / 2
                fetch()
            },
            ReadCase("REQUIRED, expireVerifiedFlags, refresh fails after expiry", REQUIRED, true, null, false, ERROR) {
                setContext()
                advanceClock(PROOF_WINDOW_SECONDS)
                responseKind = "unsigned"
                queue.removeFirst().run()
            },
            ReadCase("REQUIRED, proof expires, new context has no fallback", REQUIRED, false, null, false, ERROR) {
                setContext("subject-b")
                advanceClock(PROOF_WINDOW_SECONDS)
                assertThat(state()).isEqualTo(FlagsClientState.Reconciling)
                responseKind = "403"
                queue.removeFirst().run()
            },
            ReadCase("REQUIRED, clock set back below the last issued-at", REQUIRED, false, null, false, ERROR) {
                assertThat(state()).isEqualTo(FlagsClientState.Ready)
                now -= HOUR_SECONDS
                signedAt = now
                fetch("other")
                assertSigningFailure(assertError(), ResponseSigningFailureReason.EXPIRED_PROOF)
            },
            ReadCase("REQUIRED, refresh fails, client token changed", REQUIRED, false, null, false, null) {
                fakeDatadogContext = fakeDatadogContext.copy(clientToken = "different-token")
                responseKind = "unsigned"
                fetch()
            },
            ReadCase("OBSERVE, refresh fails, transport changed the token", OBSERVE, false, null, false, ERROR) {
                assertThat(state()).isEqualTo(FlagsClientState.Ready)
                responseKind = "emitted-token-invalid"
                fetch()
            }
        )

        @JvmStatic
        fun rumCases(): List<RumCase> = listOf(
            RumCase("RUM app changes", "application-a", false, null) { updateApp("application-b") },
            RumCase("RUM starts after init", null, true, "application-a") { updateApp("application-a") },
            RumCase("RUM stops", "application-a", true, null) { stopRum() },
            RumCase("RUM session update", "application-a", false, null) {
                updateApp("application-a", "another-session")
            }
        )

        @JvmStatic
        fun expiredAtVerificationCases(): List<Arguments> = listOf(
            Arguments.of(step("leaf expired before the build floor, device clock in leaf validity") {}, false, FLOOR),
            Arguments.of(step("clock moves back at verification, default") { stepBackAtVerification() }, false, 0L),
            Arguments.of(step("clock moves back at verification, strict") { stepBackAtVerification() }, true, 0L)
        )

        @JvmStatic
        fun supersededDeadlineCases(): List<Arguments> = listOf(
            Arguments.of(step("kept deadline, fetches in order") { repeat(2) { queue.removeFirst().run() } }, false),
            Arguments.of(
                step("replacement installs first") {
                    queue.removeLast().run()
                    assertThat(state()).isEqualTo(FlagsClientState.Ready)
                    queue.removeFirst().run()
                },
                false
            ),
            Arguments.of(step("replacement installs before the first fetch runs") { queue.removeLast().run() }, true)
        )

        @JvmStatic
        fun expiryCases(): List<Arguments> = listOf(true, false).flatMap { expire ->
            listOf(true, false).flatMap { fromStale ->
                listOf(true, false).map { byRead -> Arguments.of(expire, fromStale, byRead) }
            }
        }

        private fun step(label: String, block: Step): Named<Step> = named(label, block)

        /** A clock that moves back 31 s at the elapsed-time read of verification, after its wall-clock read. */
        private fun ResponseSigningClientTestBase.stepBackAtVerification() {
            stepAfterVerification = -CLOCK_STEP_ALLOWANCE_SECONDS - 1
            stepAtElapsedRead = 1
        }
    }
}

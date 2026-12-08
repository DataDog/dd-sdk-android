/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.datadog.android.Datadog
import com.datadog.android._InternalProxy
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.privacy.TrackingConsent
import fr.xgouchet.elmyr.junit4.ForgeRule
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.GzipSource
import okio.buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Checks the persisted flags state on ART with the real SDK core file persistence. */
internal class FlagsClearAllDataInstrumentedTest {
    @get:Rule
    val forge = ForgeRule()

    private val server = MockWebServer()
    private val assignmentStatus = AtomicInteger(HTTP_OK)
    private val clientName = UUID.randomUUID().toString()
    private val flagKey = UUID.randomUUID().toString()
    private val appContext: Context = ApplicationProvider.getApplicationContext()
    private lateinit var sdkCore: InternalSdkCore
    private lateinit var client: FlagsClient

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val status = assignmentStatus.get()
                if (status != HTTP_OK) return MockResponse().setResponseCode(status)
                val targetingKey = JSONObject(body(request))
                    .getJSONObject("data").getJSONObject("attributes")
                    .getJSONObject("subject").getString("targeting_key")
                return MockResponse().setBody(assignments(variant = targetingKey))
            }
        }
        server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
    }

    @After
    fun tearDown() {
        if (::sdkCore.isInitialized) {
            Datadog.stopInstance()
        }
        server.shutdown()
    }

    @Test
    fun mustRestoreCachedFlags_whenRestartWithoutClearAllData() {
        // Given
        val targetingKey = forge.anAlphabeticalString()
        startSdk()
        assertNull("Assignment fetch failed", setContext(targetingKey))
        awaitPersistence()

        // When
        restartSdkOffline()
        val failure = setContext(targetingKey)

        // Then
        assertNotNull("Expected the offline refresh to fail", failure)
        assertEquals(targetingKey, client.resolveStringValue(flagKey, DEFAULT_VALUE))
    }

    @Test
    fun mustDeletePersistedFlagsState_whenClearAllData() {
        // Given
        startSdk()
        assertNull("Assignment fetch failed", setContext(forge.anAlphabeticalString()))
        awaitPersistence()
        val stateFile = persistedStateFiles().single()
        assertTrue(stateFile.exists())

        // When
        Datadog.clearAllData()
        awaitClearAllData()

        // Then
        assertFalse(stateFile.exists())
        assertTrue(persistedStateFiles().isEmpty())
    }

    @Test
    fun mustLoadNoCachedFlags_whenClearAllDataThenRestart() {
        // Given
        val targetingKey = forge.anAlphabeticalString()
        startSdk()
        assertNull("Assignment fetch failed", setContext(targetingKey))
        awaitPersistence()

        // When
        Datadog.clearAllData()
        awaitClearAllData()
        restartSdkOffline()
        val failure = setContext(targetingKey)

        // Then
        assertNotNull("Expected the offline refresh to fail", failure)
        assertEquals(DEFAULT_VALUE, client.resolveStringValue(flagKey, DEFAULT_VALUE))
    }

    @Test
    fun mustPersistOnlyTheNewestContext_whenSetEvaluationContextTwice() {
        // Given
        val targetingKeyA = UUID.randomUUID().toString()
        val targetingKeyB = UUID.randomUUID().toString()
        startSdk()
        assertNull("Assignment fetch failed", setContext(targetingKeyA))
        awaitPersistence()

        // When
        assertNull("Assignment fetch failed", setContext(targetingKeyB))
        awaitPersistence()

        // Then
        val stateFile = persistedStateFiles().single()
        val content = String(stateFile.readBytes(), Charsets.ISO_8859_1)
        assertTrue(content.contains(targetingKeyB))
        assertFalse(content.contains(targetingKeyA))
    }

    private fun startSdk() {
        val configuration = Configuration.Builder(CLIENT_TOKEN, "instrumented", "clear-all-data")
            .apply { _InternalProxy.allowClearTextHttp(this) }
            .build()
        sdkCore = Datadog.initialize(appContext, configuration, TrackingConsent.GRANTED) as InternalSdkCore
        Flags.enable(
            FlagsConfiguration.Builder()
                .useCustomFlagEndpoint(server.url("/assignments").toString())
                .trackEvaluations(false)
                .trackExposures(false)
                .initializationTimeout(WAIT_MS)
                .build(),
            sdkCore
        )
        client = FlagsClient.Builder(clientName, sdkCore).build()
    }

    private fun restartSdkOffline() {
        Datadog.stopInstance()
        assignmentStatus.set(HTTP_UNAVAILABLE)
        startSdk()
    }

    private fun setContext(targetingKey: String): Throwable? {
        val completed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        client.setEvaluationContext(
            EvaluationContext(targetingKey),
            object : EvaluationContextCallback {
                override fun onSuccess() = completed.countDown()
                override fun onFailure(error: Throwable) {
                    failure.set(error)
                    completed.countDown()
                }
            }
        )
        assertTrue("Assignment callback timed out", completed.await(WAIT_MS, TimeUnit.MILLISECONDS))
        return failure.get()
    }

    // The storage executor is single-threaded, so an empty task runs after all earlier writes.
    private fun awaitPersistence() {
        sdkCore.getPersistenceExecutorService().submit {}.get(WAIT_MS, TimeUnit.MILLISECONDS)
    }

    // clearAllData() submits the data store clear from the context thread to the storage executor.
    private fun awaitClearAllData() {
        sdkCore.flushContextThread()
        awaitPersistence()
    }

    // The data store keeps the state of one client in one file, whose name ends with the client name.
    private fun persistedStateFiles(): List<File> = appContext.cacheDir.walkTopDown()
        .filter { file ->
            file.isFile &&
                file.name.endsWith(clientName) &&
                file.parentFile?.name == FLAGS_DATA_STORE_DIR &&
                file.parentFile?.parentFile?.name?.startsWith(DATA_STORE_ROOT_DIR_PREFIX) == true
        }
        .toList()

    private fun body(request: RecordedRequest): String = if (request.getHeader("Content-Encoding") == "gzip") {
        GzipSource(request.body).buffer().use { it.readUtf8() }
    } else {
        request.body.readUtf8()
    }

    private fun assignments(variant: String): String {
        val flag = JSONObject()
            .put("variationType", "string").put("variationValue", variant)
            .put("variationKey", "variant").put("allocationKey", "allocation")
            .put("doLog", false).put("reason", "TARGETING_MATCH").put("extraLogging", JSONObject())
        return JSONObject().put(
            "data",
            JSONObject().put("type", "precomputed-assignments").put(
                "attributes",
                JSONObject().put("flags", JSONObject().put(flagKey, flag))
            )
        ).toString()
    }

    companion object {
        private const val WAIT_MS = 60_000L
        private const val CLIENT_TOKEN = "pub00000000000000000000000000000000"
        private const val DEFAULT_VALUE = "default"
        private const val FLAGS_DATA_STORE_DIR = "flags"
        private const val DATA_STORE_ROOT_DIR_PREFIX = "datastore_v"
        private const val HTTP_OK = 200
        private const val HTTP_UNAVAILABLE = 503
    }
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.datadog.android.sdk.integration.sessionreplay.composition

import android.app.ActivityManager
import android.content.Intent
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.internal.persistence.file.advanced.FeatureFileOrchestrator
import com.datadog.android.core.internal.persistence.file.batch.PlainBatchFileReaderWriter
import com.datadog.android.internal.telemetry.TelemetryContext
import com.datadog.android.sdk.integration.sessionreplay.INITIAL_WAIT_MS
import com.datadog.android.sdk.integration.sessionreplay.ReplayRecoveryActivity
import com.datadog.android.sdk.integration.sessionreplay.SessionReplaySegmentUtils.extractSrSegmentsAsJson
import com.datadog.android.sdk.rules.HandledRequest
import com.datadog.android.sessionreplay.RECORD_TYPE_FOCUS
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_INCREMENTAL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_META
import com.datadog.android.sessionreplay.internal.storage.CompositionBatchMetadata
import com.datadog.tools.unit.ConditionWatcher
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection.HTTP_ACCEPTED
import java.net.HttpURLConnection.HTTP_UNAVAILABLE
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
internal class CompositionBatchRecoveryRestartTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val instanceName = UUID.randomUUID().toString()
    private val stateDirectory = ReplayRecoveryActivity.stateDirectory(context.filesDir, instanceName)
    private val fixtureProcessName = context.packageName + ReplayRecoveryActivity.PROCESS_SUFFIX
    private val activityManager = checkNotNull(context.getSystemService(ActivityManager::class.java))
    private val server = MockWebServer()
    private val intake = ReplayIntake()
    private val batchReader = PlainBatchFileReaderWriter(InternalLogger.UNBOUND)
    private var storageDirectory: File? = null
    private var receipt: File? = null

    @Before
    fun startIntake() {
        server.dispatcher = intake
        server.start()
    }

    @After
    fun tearDown() {
        try {
            fixturePid()?.let { stopFixture(it) }
        } finally {
            server.shutdown()
            receipt?.delete()
            storageDirectory?.deleteRecursively()
            stateDirectory.deleteRecursively()
        }
    }

    @Test
    fun uploadOpeningCheckpointAfterLosingFirstBatchInRestartedProcess() {
        verifyRecovery(acceptOpeningBatch = false)
    }

    @Test
    fun uploadResizeAndCheckpointAfterLosingMiddleBatchInRestartedProcess() {
        verifyRecovery(acceptOpeningBatch = true)
    }

    private fun verifyRecovery(acceptOpeningBatch: Boolean) {
        // Given
        if (acceptOpeningBatch) intake.acceptOne()
        launchFixture { putExtra(ReplayRecoveryActivity.EXTRA_RECORD, true) }
        val recording = awaitFixture(ReplayRecoveryActivity.RECORDING)
        storageDirectory = recording.storage
        val batchesDirectory = File(
            recording.storage,
            FeatureFileOrchestrator.GRANTED_DIR.format(Locale.US, "session-replay")
        )
        val opening = awaitBatch(batchesDirectory, 1)
        val acknowledgement = File(
            File(context.noBackupFilesDir, "dd-replay-composition-receipts"),
            opening.metadata.stream
        )
        receipt = acknowledgement
        assertThat(opening.records.take(3).map { it.type })
            .containsExactly(RECORD_TYPE_META, RECORD_TYPE_FOCUS, RECORD_TYPE_FULL_SNAPSHOT)
        if (acceptOpeningBatch) {
            await {
                assertThat(intake.accepted()).hasSize(1)
                assertThat(acknowledgement).isFile
                assertThat(opening.file).doesNotExist()
                assertThat(acknowledgement.readLines().first()).isEqualTo(opening.metadata.token)
            }
        }

        val lastFrame = if (acceptOpeningBatch) 4 else 3
        val recorded = mutableListOf(opening)
        for (frame in 2..lastFrame) {
            val previous = recorded.last()
            await {
                assertThat(System.currentTimeMillis()).describedAs("time after the batch window")
                    .isGreaterThanOrEqualTo(previous.file.name.toLong() + BatchSize.SMALL.windowDurationMs)
            }
            launchFixture { putExtra(ReplayRecoveryActivity.EXTRA_FRAME, frame) }
            val batch = awaitBatch(batchesDirectory, frame, previous.file.name)
            assertThat(batch.metadata.predecessor).isEqualTo(previous.metadata.token)
            assertThat(batch.metadata.stream).isEqualTo(opening.metadata.stream)
            recorded += batch
        }
        launchFixture { putExtra(ReplayRecoveryActivity.EXTRA_STOP, true) }
        assertThat(awaitFixture(ReplayRecoveryActivity.STOPPED)).isEqualTo(recording)
        stopFixture(recording.pid)

        val pending = if (acceptOpeningBatch) recorded.drop(1) else recorded
        assertThat(batchFiles(batchesDirectory)).containsExactlyElementsOf(pending.map { it.file })
        val (lost, successor, intact) = pending.map { checkNotNull(readBatch(it.file)) }
        val receiptBeforeRestart = acknowledgement.takeIf { it.isFile }?.readText()
        assertThat(receiptBeforeRestart?.lineSequence()?.first())
            .isEqualTo(opening.metadata.token.takeIf { acceptOpeningBatch })

        // When
        val rejectedBeforeRestart = intake.rejected().size
        launchFixture()
        val restarted = awaitFixture(ReplayRecoveryActivity.RESTARTED)
        assertThat(restarted.pid).isNotEqualTo(recording.pid)
        assertThat(restarted.storage).isEqualTo(recording.storage)
        await { assertThat(intake.rejected().size).isGreaterThan(rejectedBeforeRestart) }
        assertSegment(intake.rejected()[rejectedBeforeRestart], lost, lost.records)
        assertThat(acknowledgement.takeIf { it.isFile }?.readText()).isEqualTo(receiptBeforeRestart)

        val lostTimestamp = lost.records.first().get("timestamp").asLong
        assertThat(lost.file.delete()).isTrue()
        assertThat(batchFiles(batchesDirectory)).containsExactly(successor.file, intact.file)
        intake.acceptAllExcept(lostTimestamp)

        // Then
        val previouslyAccepted = if (acceptOpeningBatch) 1 else 0
        await { assertThat(intake.accepted()).hasSize(previouslyAccepted + 2) }
        val (recovered, next) = intake.accepted().drop(previouslyAccepted)
        assertThat(successor.groups.first()).isNotEmpty.allMatch { it.type == RECORD_TYPE_INCREMENTAL_SNAPSHOT }
        assertThat(successor.metadata.predecessor).isEqualTo(lost.metadata.token)
        val checkpoint = checkNotNull(successor.metadata.fullSnapshot)
        val openingRecords = if (acceptOpeningBatch) {
            listOf(successor.metadata.resizeRecord)
        } else {
            successor.metadata.openingRecords.map { it.asJsonObject }
        }
        val recoveredRecords = openingRecords + checkpoint + successor.groups.drop(1).flatten()
        assertSegment(recovered, successor, recoveredRecords.sortedBy { it.get("timestamp").asLong })
        val recoveredRecordsOnWire = recovered.single().getAsJsonArray("records").map { it.asJsonObject }
        if (acceptOpeningBatch) {
            assertThat(recoveredRecordsOnWire.take(2).map { it.type })
                .containsExactly(RECORD_TYPE_INCREMENTAL_SNAPSHOT, RECORD_TYPE_FULL_SNAPSHOT)
            assertThat(recoveredRecordsOnWire.first().getAsJsonObject("data").get("source").asLong)
                .isEqualTo(VIEWPORT_RESIZE_SOURCE)
        } else {
            assertThat(recoveredRecordsOnWire.take(3).map { it.type })
                .containsExactly(RECORD_TYPE_META, RECORD_TYPE_FOCUS, RECORD_TYPE_FULL_SNAPSHOT)
        }
        assertThat(recoveredRecordsOnWire.count { it.type == RECORD_TYPE_FULL_SNAPSHOT }).isEqualTo(1)
        assertThat(intact.records).isNotEmpty.allMatch { it.type == RECORD_TYPE_INCREMENTAL_SNAPSHOT }
        assertSegment(next, intact, intact.records)
        await {
            assertThat(acknowledgement).isFile
            assertThat(acknowledgement.readLines().first()).isEqualTo(intact.metadata.token)
            assertThat(batchFiles(batchesDirectory)).isEmpty()
        }
    }

    private fun launchFixture(extras: Intent.() -> Unit = {}) {
        context.startActivity(
            Intent(context, ReplayRecoveryActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(ReplayRecoveryActivity.EXTRA_INSTANCE_NAME, instanceName)
                putExtra(ReplayRecoveryActivity.EXTRA_ENDPOINT, server.url("/").toString().removeSuffix("/"))
                extras()
            }
        )
    }

    private fun awaitFixture(state: String): Fixture {
        lateinit var result: Fixture
        await {
            val file = File(stateDirectory, state)
            val lines = if (file.isFile) file.readLines() else emptyList()
            assertThat(lines).describedAs("fixture state %s", state).hasSize(2)
            val pid = lines[0].toInt()
            assertThat(pid).isEqualTo(fixturePid()).isNotEqualTo(Process.myPid())
            result = Fixture(pid, File(context.cacheDir, lines[1]))
        }
        return result
    }

    private fun fixturePid(): Int? = activityManager.runningAppProcesses.orEmpty()
        .singleOrNull { it.processName == fixtureProcessName && it.uid == Process.myUid() }?.pid

    private fun stopFixture(pid: Int) {
        check(pid == fixturePid() && pid != Process.myPid())
        Process.killProcess(pid)
        await { assertThat(fixturePid() == pid).describedAs("fixture process %s is alive", pid).isFalse() }
    }

    private fun awaitBatch(directory: File, frame: Int, previousName: String = ""): Batch {
        lateinit var result: Batch
        await {
            val batch = batchFiles(directory).firstOrNull { it.name > previousName }?.let { readBatch(it) }
            val snapshot = batch?.metadata?.fullSnapshot
                ?: batch?.records?.firstOrNull { it.type == RECORD_TYPE_FULL_SNAPSHOT }
            val texts = snapshot?.getAsJsonObject("data")?.getAsJsonArray("wireframes")?.mapNotNull {
                it.asJsonObject.get("text")?.asString
            }
            assertThat(texts.orEmpty()).describedAs("checkpoint text in frame %s", frame)
                .contains(ReplayRecoveryActivity.frameText(frame))
            result = checkNotNull(batch)
        }
        return result
    }

    private fun batchFiles(directory: File): List<File> = directory.listFiles().orEmpty()
        .filter { it.isFile && it.name.toLongOrNull() != null }
        .sortedBy { it.name }

    private fun readBatch(file: File): Batch? {
        val events = batchReader.readData(file, TelemetryContext(featureName = "session-replay"))
        val metadata = events.firstOrNull()?.metadata?.let { CompositionBatchMetadata.decode(it) } ?: return null
        return Batch(file, metadata, events.map { JsonParser.parseString(it.data.decodeToString()).asJsonObject })
    }

    private fun assertSegment(upload: List<JsonObject>, source: Batch, records: List<JsonObject>) {
        assertThat(upload).hasSize(1)
        val segment = upload.single()
        listOf("application", "session", "view").forEach { key ->
            assertThat(segment.getAsJsonObject(key).get("id")).isEqualTo(source.events.first().get("${key}_id"))
        }
        assertThat(segment.getAsJsonArray("records").toList()).containsExactlyElementsOf(records)
    }

    private fun await(assertion: () -> Unit) {
        ConditionWatcher {
            assertion()
            true
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
    }

    private data class Fixture(val pid: Int, val storage: File)

    private data class Batch(
        val file: File,
        val metadata: CompositionBatchMetadata,
        val events: List<JsonObject>
    ) {
        val groups: List<List<JsonObject>> get() = events.map { event ->
            event.getAsJsonArray("records").map { it.asJsonObject }
        }
        val records: List<JsonObject> get() = groups.flatten().sortedBy { it.get("timestamp").asLong }
    }

    private class ReplayIntake : Dispatcher() {
        private val attempts = CopyOnWriteArrayList<Attempt>()
        private var allowFirst = false
        private var withheldTimestamp: Long? = null

        @Synchronized
        fun acceptOne() {
            allowFirst = true
        }

        @Synchronized
        fun acceptAllExcept(timestamp: Long) {
            withheldTimestamp = timestamp
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.path != "/replay") return MockResponse().setResponseCode(HTTP_ACCEPTED)
            val segments = HandledRequest(requestBuffer = request.body).extractSrSegmentsAsJson().map {
                it.asJsonObject
            }
            val timestamp = segments.first().getAsJsonArray("records").first().asJsonObject.get("timestamp").asLong
            return synchronized(this) {
                val accepted = allowFirst || (withheldTimestamp != null && timestamp != withheldTimestamp)
                allowFirst = false
                attempts.add(Attempt(accepted, segments))
                MockResponse().setResponseCode(if (accepted) HTTP_ACCEPTED else HTTP_UNAVAILABLE)
                    .setBody("{}")
            }
        }

        fun accepted(): List<List<JsonObject>> = attempts.filter { it.accepted }.map { it.segments }
        fun rejected(): List<List<JsonObject>> = attempts.filterNot { it.accepted }.map { it.segments }

        private data class Attempt(val accepted: Boolean, val segments: List<JsonObject>)
    }

    companion object {
        private const val VIEWPORT_RESIZE_SOURCE = 4L

        private val JsonObject.type: Long get() = get("type").asLong
    }
}

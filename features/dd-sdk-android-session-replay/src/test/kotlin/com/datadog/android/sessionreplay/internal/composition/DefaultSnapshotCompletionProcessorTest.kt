/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentityKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframeKind
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.storage.RecordWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(ForgeExtension::class),
    ExtendWith(MockitoExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DefaultSnapshotCompletionProcessorTest {

    @Mock lateinit var mockDiffSnapshots: (CapturedFullSnapshot, CapturedFullSnapshot) -> CapturedMutationSet?

    @BeforeEach
    fun `set up`() {
        whenever(mockDiffSnapshots.invoke(any(), any())).thenAnswer { invocation ->
            val fakeCurrent = invocation.getArgument<CapturedFullSnapshot>(1)
            CapturedMutationSet(timestamp = fakeCurrent.timestamp, scope = fakeCurrent.scope)
        }
    }

    @ParameterizedTest
    @CsvSource("true,false,false", "false,true,false", "true,true,false", "true,false,true")
    fun `M keep tree references resolvable after each record W process() { wireframes added or removed }`(
        fakeAdd: Boolean,
        fakeRemove: Boolean,
        fakeReorder: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeTree = forge.aCompositionTestTree()
        val fakeAddedIdentity = fakeTree.factory.shapeWireframe(fakeTree.factory.layer(fakeTree.window, "added"))
        val fakeAddedWireframe = (fakeTree.wireframe as CapturedWireframe.Shape).copy(identity = fakeAddedIdentity)
        val fakeBaseWireframes = buildList {
            add(fakeTree.wireframe)
            if (fakeReorder) {
                val fakeSecondLayer = fakeTree.factory.layer(fakeTree.window, "second")
                val fakeSecondIdentity = fakeTree.factory.shapeWireframe(fakeSecondLayer)
                add(fakeTree.wireframe.copy(identity = fakeSecondIdentity))
            }
        }
        val fakeBaseSnapshot = fakeTree.snapshot.copy(
            layers = listOf(
                fakeTree.layer.copy(children = fakeBaseWireframes.map { CapturedChild.Wireframe(it.identity) })
            ),
            wireframes = fakeBaseWireframes
        )
        val fakeWireframes = buildList {
            if (!fakeRemove) addAll(fakeBaseWireframes)
            if (fakeAdd) add(fakeAddedWireframe)
        }.let { if (fakeReorder) it.reversed() else it }
        val fakeNextSnapshot = fakeTree.snapshot.copy(
            timestamp = fakeTree.snapshot.timestamp + 1,
            layers = listOf(
                fakeTree.layer.copy(children = fakeWireframes.map { CapturedChild.Wireframe(it.identity) })
            ),
            wireframes = fakeWireframes
        )
        val fixture = Fixture(fakeTree.scope.value, "application", "session")
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeNextSnapshot.timestamp,
            scope = fakeTree.scope,
            updates = CapturedChange.Set(
                listOf(
                    CapturedLayerUpdate(
                        identity = fakeTree.layer.identity,
                        children = CapturedChange.Set(fakeNextSnapshot.layers.single().children)
                    )
                )
            )
        )
        whenever(mockDiffSnapshots.invoke(fakeBaseSnapshot, fakeNextSnapshot)).thenReturn(fakeMutation)
        val fakeTreeRecord = MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
            timestamp = fakeNextSnapshot.timestamp,
            data = MobileSegment.MobileIncrementalData.CompositionTreeMutationData(
                updates = listOf(
                    MobileSegment.CompositionLayerUpdate(
                        id = fakeTree.layer.identity.wireId,
                        children = fakeWireframes.map {
                            MobileSegment.CompositionLayerChild(MobileSegment.Type.WIREFRAME, it.identity.wireId)
                        }
                    )
                )
            )
        )
        val fakeWireframeRecord = MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
            timestamp = fakeNextSnapshot.timestamp,
            data = MobileSegment.MobileIncrementalData.MobileMutationData(
                adds = fakeWireframes.mapIndexedNotNull { index, wireframe ->
                    if (!fakeReorder && wireframe.identity != fakeAddedIdentity) return@mapIndexedNotNull null
                    MobileSegment.Add(
                        previousId = fakeWireframes.getOrNull(index - 1)?.identity?.wireId,
                        wireframe = MobileSegment.Wireframe.ShapeWireframe(
                            id = wireframe.identity.wireId,
                            x = wireframe.bounds.x,
                            y = wireframe.bounds.y,
                            width = wireframe.bounds.width,
                            height = wireframe.bounds.height
                        )
                    )
                },
                removes = if (fakeRemove || fakeReorder) {
                    fakeBaseWireframes.map { MobileSegment.Remove(it.identity.wireId) }
                } else {
                    emptyList()
                },
                updates = emptyList()
            )
        )
        whenever(fixture.wireMapper.mapMutation(any(), eq(fakeBaseSnapshot)))
            .thenReturn(CaptureWireMappingResult.Success(fakeTreeRecord))
        whenever(fixture.wireMapper.mapWireframeMutation(fakeBaseSnapshot, fakeNextSnapshot))
            .thenReturn(CaptureWireMappingResult.Success(fakeWireframeRecord))

        // When
        fixture.processor.process(fixture.capture(fakeBaseSnapshot))
        fixture.processor.process(fixture.capture(fakeNextSnapshot))

        // Then
        verify(mockDiffSnapshots).invoke(fakeBaseSnapshot, fakeNextSnapshot)
        verify(fixture.wireMapper).mapMutation(fakeMutation, fakeBaseSnapshot)
        verify(fixture.wireMapper).mapWireframeMutation(fakeBaseSnapshot, fakeNextSnapshot)
        val fakeWrites = argumentCaptor<EnrichedRecord>()
        verify(fixture.writer, times(2)).write(fakeWrites.capture(), any())
        val fakeRecords = fakeWrites.allValues.last().records
        val fakeAvailableIds = fakeBaseWireframes.mapTo(mutableSetOf()) { it.identity.wireId }
        var fakeReferencedIds = fakeAvailableIds.toSet()
        fakeRecords.forEach { record ->
            val fakeData = (record as MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord).data
            when (fakeData) {
                is MobileSegment.MobileIncrementalData.MobileMutationData -> {
                    fakeData.removes.forEach { fakeAvailableIds -= it.id }
                    fakeData.adds.forEach {
                        it.previousId?.let { previousId -> assertThat(fakeAvailableIds).contains(previousId) }
                        fakeAvailableIds += (it.wireframe as MobileSegment.Wireframe.ShapeWireframe).id
                    }
                }
                is MobileSegment.MobileIncrementalData.CompositionTreeMutationData -> {
                    val fakeChildren = fakeData.updates.orEmpty().lastOrNull()?.children
                    fakeReferencedIds = fakeChildren?.map { it.id }?.toSet() ?: fakeReferencedIds
                }
                is MobileSegment.MobileIncrementalData.TouchData,
                is MobileSegment.MobileIncrementalData.ViewportResizeData,
                is MobileSegment.MobileIncrementalData.PointerInteractionData -> error("Unexpected incremental record")
            }
            assertThat(fakeAvailableIds).containsAll(fakeReferencedIds)
        }
        assertThat(fakeAvailableIds).containsExactlyInAnyOrderElementsOf(fakeWireframes.map { it.identity.wireId })
        assertThat(fakeReferencedIds).isEqualTo(fakeAvailableIds)
        assertThat(fakeRecords).hasSize(if (fakeAdd && fakeRemove) 3 else 2)
    }

    @Test
    fun `M emit a mutation on the second cycle W process { nothing changed }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        val fakeMutation = CapturedMutationSet(
            timestamp = tree.snapshot.timestamp,
            scope = tree.scope,
            root = CapturedChange.Set(tree.root)
        )
        whenever(mockDiffSnapshots.invoke(tree.snapshot, tree.snapshot)).thenReturn(fakeMutation)
        val fullRecord = mock<MobileSegment.MobileRecord.MobileFullSnapshotRecord>()
        val incrementalRecord = mock<MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord>()
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(fullRecord))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(incrementalRecord))

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then
        verify(fixture.wireMapper).mapFullSnapshot(tree.snapshot)
        verify(mockDiffSnapshots).invoke(tree.snapshot, tree.snapshot)
        verify(fixture.wireMapper).mapMutation(fakeMutation, tree.snapshot)
        verify(fixture.writer).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    openingRecords(tree.snapshot) + fullRecord
                )
            ),
            any()
        )
        verify(fixture.writer).write(
            eq(EnrichedRecord(fakeApplicationId, fakeSessionId, tree.scope.value, listOf(incrementalRecord))),
            any()
        )
    }

    @Test
    fun `M emit both mutation records W process { layer and wireframe content both changed }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        val layerMutationRecord = mock<MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord>()
        val wireframeMutationRecord = mock<MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord>()
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(mock()))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(layerMutationRecord))
        whenever(fixture.wireMapper.mapWireframeMutation(eq(tree.snapshot), any()))
            .thenReturn(CaptureWireMappingResult.Success(wireframeMutationRecord))

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then: both the layer-structure mutation and the independently-computed wireframe-content
        // mutation are written together, in the same cycle - neither one forces a full snapshot.
        verify(fixture.writer).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    listOf(layerMutationRecord, wireframeMutationRecord)
                )
            ),
            any()
        )
    }

    @Test
    fun `M emit only the layer mutation W process { nothing changed at the wireframe level }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        val layerMutationRecord = mock<MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord>()
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(mock()))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(layerMutationRecord))

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then
        verify(fixture.writer).write(
            eq(EnrichedRecord(fakeApplicationId, fakeSessionId, tree.scope.value, listOf(layerMutationRecord))),
            any()
        )
    }

    @Test
    fun `M emit a full snapshot W process { new RUM view since last accepted }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val firstTree = forge.aCompositionTestTree(scopeValue = "view-a")
        val secondTree = forge.aCompositionTestTree(scopeValue = "view-b")
        val fixture = Fixture(firstTree.scope.value, fakeApplicationId, fakeSessionId)
        whenever(fixture.wireMapper.mapFullSnapshot(any()))
            .thenReturn(CaptureWireMappingResult.Success(mock()))

        // When
        fixture.processor.process(fixture.capture(firstTree.snapshot))
        fixture.setCurrentRumView(secondTree.scope.value, fakeApplicationId, fakeSessionId)
        fixture.processor.process(fixture.capture(secondTree.snapshot))

        // Then
        verify(fixture.wireMapper).mapFullSnapshot(firstTree.snapshot)
        verify(fixture.wireMapper).mapFullSnapshot(secondTree.snapshot)
        verify(fixture.wireMapper, never()).mapMutation(any(), any())
        verifyNoInteractions(mockDiffSnapshots)
    }

    @Test
    fun `M keep writing a delta W process() { same view after three seconds }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        whenever(fixture.wireMapper.mapFullSnapshot(any()))
            .thenReturn(CaptureWireMappingResult.Success(mock()))

        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(mock()))
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.clock.nowNs += 3_000_000_000L
        val laterSnapshot = tree.snapshot.copy(timestamp = tree.snapshot.timestamp + 3_000L)

        // When
        fixture.processor.process(fixture.capture(laterSnapshot))

        // Then
        verify(fixture.wireMapper).mapFullSnapshot(tree.snapshot)
        verify(fixture.wireMapper, never()).mapFullSnapshot(laterSnapshot)
        verify(fixture.wireMapper).mapMutation(any(), eq(tree.snapshot))
    }

    @Test
    fun `M emit a viewport resize before the delta W process() { rotated view }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        val firstViewportSize = tree.snapshot.viewportSize
        val rotatedViewportSize = CapturedViewportSize(firstViewportSize.height + 1L, firstViewportSize.width)
        val rotatedSnapshot = tree.snapshot.copy(viewportSize = rotatedViewportSize)
        val firstFullRecord = mock<MobileSegment.MobileRecord.MobileFullSnapshotRecord>()
        val rotationDelta = mock<MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord>()
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(firstFullRecord))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(rotationDelta))

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(rotatedSnapshot))

        // Then
        verify(fixture.wireMapper, never()).mapFullSnapshot(rotatedSnapshot)
        verify(fixture.writer).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    openingRecords(tree.snapshot) + firstFullRecord
                )
            ),
            any()
        )
        verify(fixture.writer).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    listOf(
                        MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
                            timestamp = rotatedSnapshot.timestamp,
                            data = MobileSegment.MobileIncrementalData.ViewportResizeData(
                                width = rotatedViewportSize.width,
                                height = rotatedViewportSize.height
                            )
                        ),
                        rotationDelta
                    )
                )
            ),
            any()
        )
    }

    @Test
    fun `M keep viewport resize when falling back to a full snapshot W process() { invalid wireframe delta }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val viewport = tree.snapshot.viewportSize
        val rotated = tree.snapshot.copy(viewportSize = CapturedViewportSize(viewport.height + 1, viewport.width))
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        val fakeFullSnapshot = mock<MobileSegment.MobileRecord.MobileFullSnapshotRecord>()
        whenever(
            fixture.wireMapper.mapFullSnapshot(any())
        ).thenReturn(CaptureWireMappingResult.Success(fakeFullSnapshot))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(mock()))
        whenever(fixture.wireMapper.mapWireframeMutation(tree.snapshot, rotated))
            .thenReturn(CaptureWireMappingResult.Invalid(emptyList()))
        fixture.processor.process(fixture.capture(tree.snapshot))

        // When
        fixture.processor.process(fixture.capture(rotated))

        // Then
        val writes = argumentCaptor<EnrichedRecord>()
        verify(fixture.writer, times(2)).write(writes.capture(), any())
        val resize = MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
            timestamp = rotated.timestamp,
            data = MobileSegment.MobileIncrementalData.ViewportResizeData(
                rotated.viewportSize.width,
                rotated.viewportSize.height
            )
        )
        assertThat(writes.secondValue.records).containsExactly(resize, fakeFullSnapshot)
    }

    @ParameterizedTest
    @CsvSource("false", "true")
    fun `M retry as a full snapshot W process { computed mutation fails validation }`(
        fakeWireframeFailure: Boolean,
        @Mock mockInternalLogger: InternalLogger,
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(
            tree.scope.value,
            fakeApplicationId,
            fakeSessionId,
            internalLogger = mockInternalLogger
        )
        val fullRecord = mock<MobileSegment.MobileRecord.MobileFullSnapshotRecord>()
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(fullRecord))
        val failure = CaptureWireMappingResult.Invalid(emptyList())
        if (fakeWireframeFailure) {
            whenever(fixture.wireMapper.mapWireframeMutation(eq(tree.snapshot), any())).thenReturn(failure)
        } else {
            whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot))).thenReturn(failure)
        }

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            DefaultSnapshotCompletionProcessor.INVALID_MUTATION_MESSAGE,
            onlyOnce = true,
            mode = times(2),
            additionalProperties = mapOf(
                DefaultSnapshotCompletionProcessor.VALIDATION_ERROR_CODES_PROPERTY to emptyList<String>(),
                DefaultSnapshotCompletionProcessor.VALIDATION_FAILURE_COUNT_PROPERTY to 0
            )
        )
        verify(fixture.writer).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    openingRecords(tree.snapshot) + fullRecord
                )
            ),
            any()
        )
        verify(fixture.writer, times(2)).write(
            eq(EnrichedRecord(fakeApplicationId, fakeSessionId, tree.scope.value, listOf(fullRecord))),
            any()
        )
    }

    @Test
    fun `M leave retained state untouched W process { generation fails to accept }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fullRecord = mock<MobileSegment.MobileRecord.MobileFullSnapshotRecord>()
        val resizedLayer = tree.layer.copy(bounds = tree.layer.bounds.copy(width = 30, height = 40))
        val differentSnapshot = tree.snapshot.copy(layers = listOf(resizedLayer))
        val fixture = Fixture(tree.scope.value, fakeApplicationId, fakeSessionId)
        whenever(fixture.wireMapper.mapFullSnapshot(tree.snapshot))
            .thenReturn(CaptureWireMappingResult.Success(fullRecord))
        whenever(fixture.wireMapper.mapMutation(any(), eq(tree.snapshot)))
            .thenReturn(CaptureWireMappingResult.Success(mock()))

        // When: first cycle is accepted; the second cycle carries different content but its
        // generation is already past its deadline and must fail to accept.
        fixture.processor.process(fixture.capture(tree.snapshot, deadlineNs = 10L))
        fixture.clock.nowNs = 10L
        fixture.processor.process(fixture.capture(differentSnapshot, deadlineNs = 10L))
        fixture.clock.nowNs = 0L
        fixture.processor.process(fixture.capture(tree.snapshot, deadlineNs = 10L))

        // Then
        val fakePreviousSnapshots = argumentCaptor<CapturedFullSnapshot>()
        val fakeCurrentSnapshots = argumentCaptor<CapturedFullSnapshot>()
        verify(mockDiffSnapshots, times(2)).invoke(fakePreviousSnapshots.capture(), fakeCurrentSnapshots.capture())
        assertThat(fakePreviousSnapshots.allValues).containsExactly(tree.snapshot, tree.snapshot)
        assertThat(fakeCurrentSnapshots.allValues).containsExactly(differentSnapshot, tree.snapshot)
        verify(fixture.wireMapper, times(2)).mapMutation(any(), eq(tree.snapshot))
        verify(fixture.writer, times(1)).write(
            eq(
                EnrichedRecord(
                    fakeApplicationId,
                    fakeSessionId,
                    tree.scope.value,
                    openingRecords(tree.snapshot) + fullRecord
                )
            ),
            any()
        )
    }

    @Test
    fun `M retry opening records and a full snapshot W process() { initial persistence is unconfirmed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, "application", "session")
        fixture.confirmWrites = false

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.persistenceCallbacks.last().invoke()
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then
        val records = argumentCaptor<EnrichedRecord>()
        verify(fixture.writer, times(3)).write(records.capture(), any())
        records.allValues.take(2).forEach {
            assertThat(it.records.take(2)).isEqualTo(openingRecords(tree.snapshot))
            assertThat(it.records.last()).isInstanceOf(MobileSegment.MobileRecord.MobileFullSnapshotRecord::class.java)
        }
        assertThat(records.lastValue.records).hasSize(1)
        assertThat(records.lastValue.records.single())
            .isInstanceOf(MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord::class.java)
    }

    @Test
    fun `M recover with a full snapshot W process() { a mutation write is unconfirmed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val changed = tree.snapshot.copy(
            layers = listOf(tree.layer.copy(bounds = tree.layer.bounds.copy(width = 42))),
            viewportSize = tree.snapshot.viewportSize.copy(width = tree.snapshot.viewportSize.width + 1)
        )
        val fixture = Fixture(tree.scope.value, "application", "session")
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.confirmWrites = false
        fixture.processor.process(fixture.capture(changed))

        // When
        fixture.processor.process(fixture.capture(changed))

        // Then
        val records = argumentCaptor<EnrichedRecord>()
        verify(fixture.writer, times(3)).write(records.capture(), any())
        assertThat(records.secondValue.records.last())
            .isInstanceOf(MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord::class.java)
        assertThat(records.lastValue.records.take(2)).isEqualTo(openingRecords(changed))
        assertThat(
            records.lastValue.records.last()
        ).isInstanceOf(MobileSegment.MobileRecord.MobileFullSnapshotRecord::class.java)
    }

    @Test
    fun `M ignore older persistence acknowledgements W process() { newer writes remain unconfirmed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fixture = Fixture(tree.scope.value, "application", "session")
        fixture.confirmWrites = false
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.processor.process(fixture.capture(tree.snapshot))
        fixture.persistenceCallbacks.first().invoke()

        // When
        fixture.processor.process(fixture.capture(tree.snapshot))

        // Then
        val records = argumentCaptor<EnrichedRecord>()
        verify(fixture.writer, times(3)).write(records.capture(), any())
        assertThat(
            records.lastValue.records.last()
        ).isInstanceOf(MobileSegment.MobileRecord.MobileFullSnapshotRecord::class.java)
    }

    @Test
    fun `M fall back to a full snapshot W process() { diff function returns null }`(forge: Forge) {
        // Given
        val fakeTree = forge.aCompositionTestTree()
        val fixture = Fixture(fakeTree.scope.value, "application", "session")
        whenever(mockDiffSnapshots.invoke(fakeTree.snapshot, fakeTree.snapshot)).thenReturn(null)
        fixture.processor.process(fixture.capture(fakeTree.snapshot))

        // When
        fixture.processor.process(fixture.capture(fakeTree.snapshot))

        // Then
        verify(mockDiffSnapshots).invoke(fakeTree.snapshot, fakeTree.snapshot)
        verify(fixture.wireMapper, times(2)).mapFullSnapshot(fakeTree.snapshot)
        verify(fixture.wireMapper, never()).mapMutation(any(), any())
        verify(fixture.wireMapper, never()).mapWireframeMutation(any(), any())
    }

    @Test
    fun `M report visible embedded slots only after a successful write W process()`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        @StringForgery fakeVisibleSlotId: String,
        @StringForgery fakeHiddenSlotId: String,
        @Mock mockEmbeddedContentSlotRegistry: EmbeddedContentSlotRegistry,
        forge: Forge
    ) {
        // Given
        val fakeTree = forge.aCompositionTestTree()
        val fakeVisible = CapturedWireframe.EmbeddedContent(
            identity = fakeTree.layer.identity.copy(
                kind = CapturedIdentityKind.WIREFRAME,
                wireframeKind = CapturedWireframeKind.EMBEDDED_CONTENT,
                localId = fakeVisibleSlotId,
                wireId = 1L
            ),
            bounds = fakeTree.layer.bounds,
            slotId = fakeVisibleSlotId,
            isVisible = true
        )
        val fakeHidden = fakeVisible.copy(
            identity = fakeVisible.identity.copy(localId = fakeHiddenSlotId, wireId = 2L),
            slotId = fakeHiddenSlotId,
            isVisible = false
        )
        val fakeSnapshot = fakeTree.snapshot.copy(
            wireframes = fakeTree.snapshot.wireframes + fakeVisible + fakeHidden
        )
        val fixture = Fixture(
            fakeTree.scope.value,
            fakeApplicationId,
            fakeSessionId,
            embeddedContentSlotRegistry = mockEmbeddedContentSlotRegistry
        )
        fixture.confirmWrites = false

        // When
        fixture.processor.process(fixture.capture(fakeSnapshot))

        // Then
        verifyNoInteractions(mockEmbeddedContentSlotRegistry)

        // When
        fixture.persistenceCallbacks.single().invoke()

        // Then
        verify(mockEmbeddedContentSlotRegistry).onPlaceholdersWritten(
            fakeTree.scope.value,
            fakeSnapshot.timestamp,
            setOf(fakeVisibleSlotId)
        )
    }

    private fun openingRecords(snapshot: CapturedFullSnapshot): List<MobileSegment.MobileRecord> {
        val viewportSize = snapshot.viewportSize
        return listOf(
            MobileSegment.MobileRecord.MetaRecord(
                timestamp = snapshot.timestamp,
                data = MobileSegment.Data1(width = viewportSize.width, height = viewportSize.height)
            ),
            MobileSegment.MobileRecord.FocusRecord(
                timestamp = snapshot.timestamp,
                data = MobileSegment.Data2(hasFocus = true)
            )
        )
    }

    private class FakeClock(var nowNs: Long = 0L) : CaptureTimeProvider {
        override fun elapsedRealtimeNanos(): Long = nowNs
    }

    private inner class Fixture(
        initialViewId: String,
        applicationId: String,
        sessionId: String,
        internalLogger: InternalLogger = mock(),
        val wireMapper: CapturedTreeWireMapper = mock {
            on { mapFullSnapshot(any()) } doReturn CaptureWireMappingResult.Success(mock())
            on { mapMutation(any(), any()) } doReturn CaptureWireMappingResult.Success(mock())
            on { mapWireframeMutation(any(), any()) } doReturn CaptureWireMappingResult.Success(null)
        },
        embeddedContentSlotRegistry: EmbeddedContentSlotRegistry? = null
    ) {
        var confirmWrites = true
        val persistenceCallbacks = mutableListOf<() -> Unit>()
        val writer: RecordWriter = mock {
            on { write(any(), any()) } doAnswer { invocation ->
                val callback = invocation.getArgument<() -> Unit>(1)
                persistenceCallbacks += callback
                if (confirmWrites) callback()
                Unit
            }
        }
        val clock = FakeClock()
        val rumContextProvider: RumContextProvider = mock()
        val processor = DefaultSnapshotCompletionProcessor(
            rumContextProvider = rumContextProvider,
            recordWriter = writer,
            internalLogger = internalLogger,
            wireMapper = wireMapper,
            diffSnapshots = mockDiffSnapshots,
            embeddedContentSlotRegistry = embeddedContentSlotRegistry
        )

        init {
            setCurrentRumView(initialViewId, applicationId, sessionId)
        }

        fun setCurrentRumView(viewId: String, applicationId: String, sessionId: String) {
            whenever(rumContextProvider.getRumContext())
                .thenReturn(SessionReplayRumContext(applicationId, sessionId, viewId))
        }

        fun capture(snapshot: CapturedFullSnapshot, deadlineNs: Long = Long.MAX_VALUE / 2): CompletedSnapshotCapture =
            CompletedSnapshotCapture(CaptureGenerationContext(1L, 0L, deadlineNs, clock), snapshot)
    }
}

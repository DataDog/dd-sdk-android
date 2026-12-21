/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedSnapshotDifferTest {

    @Test
    fun `M produce an all-unchanged mutation W diff { nothing changed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()

        val equivalent = tree.snapshot.copy(
            root = tree.root.copy(children = tree.root.children.toList()),
            layers = tree.snapshot.layers.map {
                it.copy(children = it.children.toList(), modifiers = it.modifiers.toList())
            },
            wireframes = tree.snapshot.wireframes.map { (it as CapturedWireframe.Shape).copy() }
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, equivalent)

        // Then
        assertThat(mutation).isEqualTo(
            CapturedMutationSet(timestamp = tree.snapshot.timestamp, scope = tree.scope)
        )
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M return null W diff { scope differs }`(forge: Forge) {
        // Given
        val previous = forge.aCompositionTestTree()
        val current = forge.aCompositionTestTree(scopeValue = "other-view")

        // When
        val mutation = CapturedSnapshotDiffer.diff(previous.snapshot, current.snapshot)

        // Then
        assertThat(mutation).isNull()
    }

    @Test
    fun `M add a new layer W diff { layer added }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val newLayerIdentity = tree.factory.layer(tree.window, "new-layer")
        val newLayer = CapturedLayer(
            identity = newLayerIdentity,
            kind = CapturedLayerKind.COMPOSITION_LAYER,
            bounds = CapturedBounds(9, 9, 9, 9),
            children = emptyList()
        )
        val rootWithNewChild = tree.root.copy(
            children = tree.root.children + CapturedChild.Layer(newLayerIdentity)
        )
        val current = tree.snapshot.copy(
            root = rootWithNewChild,
            layers = tree.snapshot.layers + newLayer
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        assertThat((mutation.adds as CapturedChange.Set).value).containsExactly(newLayer)
        assertThat(mutation.root).isEqualTo(CapturedChange.Set(rootWithNewChild))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M remove a layer and its wireframe together W diff { subtree removed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val rootWithoutLayer = tree.root.copy(children = emptyList())
        val current = tree.snapshot.copy(
            root = rootWithoutLayer,
            layers = emptyList(),
            wireframes = emptyList()
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        assertThat((mutation.removes as CapturedChange.Set).value).containsExactly(tree.layer.identity)
        assertThat(mutation.root).isEqualTo(CapturedChange.Set(rootWithoutLayer))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M emit a sparse bounds update W diff { layer resized }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val resizedLayer = tree.layer.copy(
            bounds = tree.layer.bounds.copy(width = tree.layer.bounds.width + 1, height = tree.layer.bounds.height + 1)
        )
        val current = tree.snapshot.copy(layers = listOf(resizedLayer))

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        val update = (mutation.updates as CapturedChange.Set).value.single()
        assertThat(update.identity).isEqualTo(tree.layer.identity)
        assertThat(update.x).isEqualTo(CapturedChange.Unchanged)
        assertThat(update.y).isEqualTo(CapturedChange.Unchanged)
        assertThat(update.width).isEqualTo(CapturedChange.Set(tree.layer.bounds.width + 1))
        assertThat(update.height).isEqualTo(CapturedChange.Set(tree.layer.bounds.height + 1))
        assertThat(update.children).isEqualTo(CapturedChange.Unchanged)
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M emit a children update W diff { layer reparented }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val movedLayer = tree.layer.copy(children = emptyList())
        val current = tree.snapshot.copy(
            layers = listOf(movedLayer),
            wireframes = emptyList()
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        val update = (mutation.updates as CapturedChange.Set).value.single()
        assertThat(update.children).isEqualTo(CapturedChange.Set(emptyList<CapturedChild>()))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M emit a modifiers update W diff { layer modifiers changed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val modifiedLayer = tree.layer.copy(modifiers = listOf(CapturedModifier.Opacity(0.5)))
        val current = tree.snapshot.copy(layers = listOf(modifiedLayer))

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        val update = (mutation.updates as CapturedChange.Set).value.single()
        assertThat(update.modifiers).isEqualTo(CapturedChange.Set(listOf(CapturedModifier.Opacity(0.5))))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M ignore it and diff layers normally W diff { a persisting wireframe's content changed }`(
        @LongForgery fakeX: Long,
        @LongForgery fakeY: Long,
        @LongForgery fakeWidth: Long,
        @LongForgery fakeHeight: Long,
        forge: Forge
    ) {
        // Given: a wireframe's own content changing is delivered separately by
        // DefaultCapturedTreeWireMapper#mapWireframeMutation - this differ only cares about layers,
        // which are untouched here, so the result is the same all-unchanged mutation as if nothing
        // had changed at all.
        val tree = forge.aCompositionTestTree()
        val changedWireframe = (tree.wireframe as CapturedWireframe.Shape).copy(
            bounds = CapturedBounds(fakeX, fakeY, fakeWidth, fakeHeight)
        )
        val current = tree.snapshot.copy(wireframes = listOf(changedWireframe))

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        assertThat(mutation).isEqualTo(CapturedMutationSet(timestamp = tree.snapshot.timestamp, scope = tree.scope))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M emit a children update W diff { a brand new wireframe appears }`(
        @LongForgery fakeX: Long,
        @LongForgery fakeY: Long,
        @LongForgery fakeWidth: Long,
        @LongForgery fakeHeight: Long,
        forge: Forge
    ) {
        // Given: the new wireframe's own definition is delivered separately by
        // DefaultCapturedTreeWireMapper#mapWireframeMutation - this differ only needs to notice
        // that the owning layer's children list changed.
        val tree = forge.aCompositionTestTree()
        val newWireframeIdentity = tree.factory.placeholderWireframe(tree.layer.identity)
        val newWireframe = CapturedWireframe.PrivacyPlaceholder(
            identity = newWireframeIdentity,
            bounds = CapturedBounds(fakeX, fakeY, fakeWidth, fakeHeight)
        )
        val newChildren = tree.layer.children + CapturedChild.Wireframe(newWireframeIdentity)
        val layerWithNewChild = tree.layer.copy(children = newChildren)
        val current = tree.snapshot.copy(
            layers = listOf(layerWithNewChild),
            wireframes = tree.snapshot.wireframes + newWireframe
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        checkNotNull(mutation)
        val update = (mutation.updates as CapturedChange.Set).value.single()
        assertThat(update.identity).isEqualTo(tree.layer.identity)
        assertThat(update.children).isEqualTo(CapturedChange.Set(newChildren))
        assertValidMutation(mutation, tree.snapshot)
    }

    @Test
    fun `M return null W diff { current has no root }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val current = tree.snapshot.copy(root = null)

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        assertThat(mutation).isNull()
    }

    @ParameterizedTest
    @CsvSource("true,false,false", "false,true,false", "true,true,false", "true,false,true")
    fun `M update layer children W diff() { wireframes added removed or reordered }`(
        fakeAdd: Boolean,
        fakeRemove: Boolean,
        fakeReorder: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeTree = forge.aCompositionTestTree()
        val fakeShape = fakeTree.wireframe as CapturedWireframe.Shape
        val fakeSecond = fakeShape.copy(
            identity = fakeTree.factory.shapeWireframe(fakeTree.factory.layer(fakeTree.window, "second"))
        )
        val fakeAdded = fakeShape.copy(
            identity = fakeTree.factory.shapeWireframe(fakeTree.factory.layer(fakeTree.window, "added"))
        )
        val fakePreviousWireframes = if (fakeReorder) listOf(fakeShape, fakeSecond) else listOf(fakeShape)
        val fakeCurrentWireframes = (
            fakePreviousWireframes.takeUnless { fakeRemove }.orEmpty() + listOfNotNull(fakeAdded.takeIf { fakeAdd })
            ).let { if (fakeReorder) it.reversed() else it }
        val fakePrevious = fakeTree.snapshot.copy(
            layers = listOf(
                fakeTree.layer.copy(children = fakePreviousWireframes.map { CapturedChild.Wireframe(it.identity) })
            ),
            wireframes = fakePreviousWireframes
        )
        val fakeChildren = fakeCurrentWireframes.map { CapturedChild.Wireframe(it.identity) }
        val fakeCurrent = fakePrevious.copy(
            timestamp = fakePrevious.timestamp + 1L,
            layers = listOf(fakeTree.layer.copy(children = fakeChildren)),
            wireframes = fakeCurrentWireframes
        )

        // When
        val mutation = CapturedSnapshotDiffer.diff(fakePrevious, fakeCurrent)

        // Then
        assertThat(mutation).isEqualTo(
            CapturedMutationSet(
                timestamp = fakeCurrent.timestamp,
                scope = fakeTree.scope,
                updates = CapturedChange.Set(
                    listOf(
                        CapturedLayerUpdate(
                            identity = fakeTree.layer.identity,
                            children = CapturedChange.Set(fakeChildren)
                        )
                    )
                )
            )
        )
        assertValidMutation(mutation, fakePrevious)
    }

    private fun assertValidMutation(mutation: CapturedMutationSet?, base: CapturedFullSnapshot) {
        checkNotNull(mutation)
        val validation = CapturedMutationValidation(mutation, base).validate()
        assertThat(validation).isEqualTo(CaptureValidationResult.Valid)
    }
}

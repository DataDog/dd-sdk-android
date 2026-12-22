/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import fr.xgouchet.elmyr.Forge

internal enum class MutationContractScenario {
    UNCHANGED,
    LAYER_ADDED,
    SUBTREE_REMOVED,
    LAYER_RESIZED,
    CHILDREN_CLEARED,
    MODIFIERS_CHANGED,
    WIREFRAME_CONTENT_CHANGED,
    WIREFRAME_ADDED,
    CHILD_WIREFRAME_ADDED,
    CHILD_WIREFRAME_REMOVED,
    CHILD_WIREFRAME_REPLACED,
    CHILD_WIREFRAMES_REORDERED
}

internal class MutationContractFixture(
    val previous: CapturedFullSnapshot,
    val current: CapturedFullSnapshot,
    val expected: CapturedMutationSet
)

internal fun Forge.aMutationContractFixture(scenario: MutationContractScenario): MutationContractFixture {
    val tree = aCompositionTestTree()
    val unchanged = CapturedMutationSet(timestamp = tree.snapshot.timestamp, scope = tree.scope)
    return when (scenario) {
        MutationContractScenario.UNCHANGED -> MutationContractFixture(
            previous = tree.snapshot,
            current = tree.snapshot.copy(
                root = tree.root.copy(children = tree.root.children.toList()),
                layers = tree.snapshot.layers.map {
                    it.copy(children = it.children.toList(), modifiers = it.modifiers.toList())
                },
                wireframes = tree.snapshot.wireframes.map { (it as CapturedWireframe.Shape).copy() }
            ),
            expected = unchanged
        )
        MutationContractScenario.LAYER_ADDED -> {
            val layer = CapturedLayer(
                identity = tree.factory.layer(tree.window, "new-layer"),
                kind = CapturedLayerKind.COMPOSITION_LAYER,
                bounds = CapturedBounds(9, 9, 9, 9),
                children = emptyList()
            )
            val root = tree.root.copy(children = tree.root.children + CapturedChild.Layer(layer.identity))
            MutationContractFixture(
                previous = tree.snapshot,
                current = tree.snapshot.copy(root = root, layers = tree.snapshot.layers + layer),
                expected = unchanged.copy(root = CapturedChange.Set(root), adds = CapturedChange.Set(listOf(layer)))
            )
        }
        MutationContractScenario.SUBTREE_REMOVED -> {
            val root = tree.root.copy(children = emptyList())
            MutationContractFixture(
                previous = tree.snapshot,
                current = tree.snapshot.copy(root = root, layers = emptyList(), wireframes = emptyList()),
                expected = unchanged.copy(
                    root = CapturedChange.Set(root),
                    removes = CapturedChange.Set(listOf(tree.layer.identity))
                )
            )
        }
        MutationContractScenario.LAYER_RESIZED -> {
            val layer = tree.layer.copy(
                bounds = tree.layer.bounds.copy(
                    width = tree.layer.bounds.width + 1,
                    height =
                        tree.layer.bounds.height + 1
                )
            )
            MutationContractFixture(
                previous = tree.snapshot,
                current = tree.snapshot.copy(layers = listOf(layer)),
                expected = unchanged.copy(
                    updates = CapturedChange.Set(
                        listOf(
                            CapturedLayerUpdate(
                                identity = tree.layer.identity,
                                width = CapturedChange.Set(layer.bounds.width),
                                height = CapturedChange.Set(layer.bounds.height)
                            )
                        )
                    )
                )
            )
        }
        MutationContractScenario.CHILDREN_CLEARED -> MutationContractFixture(
            previous = tree.snapshot,
            current = tree.snapshot.copy(
                layers = listOf(tree.layer.copy(children = emptyList())),
                wireframes = emptyList()
            ),
            expected = unchanged.copy(
                updates = CapturedChange.Set(
                    listOf(CapturedLayerUpdate(tree.layer.identity, children = CapturedChange.Set(emptyList())))
                )
            )
        )
        MutationContractScenario.MODIFIERS_CHANGED -> {
            val modifiers = listOf(CapturedModifier.Opacity(0.5))
            MutationContractFixture(
                previous = tree.snapshot,
                current = tree.snapshot.copy(layers = listOf(tree.layer.copy(modifiers = modifiers))),
                expected = unchanged.copy(
                    updates = CapturedChange.Set(
                        listOf(CapturedLayerUpdate(tree.layer.identity, modifiers = CapturedChange.Set(modifiers)))
                    )
                )
            )
        }
        MutationContractScenario.WIREFRAME_CONTENT_CHANGED -> MutationContractFixture(
            previous = tree.snapshot,
            current = tree.snapshot.copy(
                wireframes = listOf(
                    (tree.wireframe as CapturedWireframe.Shape).copy(
                        bounds = CapturedBounds(aLong(), aLong(), aLong(), aLong())
                    )
                )
            ),
            expected = unchanged
        )
        MutationContractScenario.WIREFRAME_ADDED -> {
            val wireframe = CapturedWireframe.PrivacyPlaceholder(
                identity = tree.factory.placeholderWireframe(tree.layer.identity),
                bounds = CapturedBounds(aLong(), aLong(), aLong(), aLong())
            )
            val children = tree.layer.children + CapturedChild.Wireframe(wireframe.identity)
            MutationContractFixture(
                previous = tree.snapshot,
                current = tree.snapshot.copy(
                    layers = listOf(tree.layer.copy(children = children)),
                    wireframes = tree.snapshot.wireframes + wireframe
                ),
                expected = unchanged.copy(
                    updates = CapturedChange.Set(
                        listOf(CapturedLayerUpdate(tree.layer.identity, children = CapturedChange.Set(children)))
                    )
                )
            )
        }
        MutationContractScenario.CHILD_WIREFRAME_ADDED -> tree.childWireframeContract(
            add = true,
            remove = false,
            reorder = false
        )
        MutationContractScenario.CHILD_WIREFRAME_REMOVED -> tree.childWireframeContract(
            add = false,
            remove = true,
            reorder = false
        )
        MutationContractScenario.CHILD_WIREFRAME_REPLACED -> tree.childWireframeContract(
            add = true,
            remove = true,
            reorder = false
        )
        MutationContractScenario.CHILD_WIREFRAMES_REORDERED -> tree.childWireframeContract(
            add = true,
            remove = false,
            reorder = true
        )
    }
}

internal fun windowAssemblyContract(
    rootIdentity: CapturedIdentity,
    windowIdentities: List<CapturedIdentity>,
    timestamp: Long
): CapturedFullSnapshot = CapturedFullSnapshot(
    timestamp = timestamp,
    scope = rootIdentity.scope,
    root = CapturedLayer(
        rootIdentity,
        CapturedLayerKind.SYNTHETIC_SCREEN_ROOT,
        CapturedBounds(0, 0, 300, 300),
        windowIdentities.map { CapturedChild.Layer(it) }
    ),
    layers = windowIdentities.map {
        CapturedLayer(it, CapturedLayerKind.WINDOW_ROOT, CapturedBounds(0, 0, 300, 300), emptyList())
    },
    wireframes = emptyList(),
    viewportSize = CapturedViewportSize(300, 300)
)

internal fun mixedTreeContract(
    rootIdentity: CapturedIdentity,
    windowIdentity: CapturedIdentity,
    textIdentity: CapturedIdentity,
    textWireframe: CapturedWireframe.Text,
    timestamp: Long
): CapturedFullSnapshot = CapturedFullSnapshot(
    timestamp = timestamp,
    scope = rootIdentity.scope,
    root = CapturedLayer(
        rootIdentity,
        CapturedLayerKind.SYNTHETIC_SCREEN_ROOT,
        CapturedBounds(0, 0, 300, 300),
        listOf(CapturedChild.Layer(windowIdentity))
    ),
    layers = listOf(
        CapturedLayer(
            textIdentity,
            CapturedLayerKind.NATIVE_VIEW,
            textWireframe.bounds,
            listOf(CapturedChild.Wireframe(textWireframe.identity))
        ),
        CapturedLayer(
            windowIdentity,
            CapturedLayerKind.WINDOW_ROOT,
            CapturedBounds(0, 0, 300, 300),
            listOf(CapturedChild.Layer(textIdentity))
        )
    ),
    wireframes = listOf(textWireframe),
    viewportSize = CapturedViewportSize(300, 300)
)

private fun CompositionTestTree.childWireframeContract(
    add: Boolean,
    remove: Boolean,
    reorder: Boolean
): MutationContractFixture {
    val shape = wireframe as CapturedWireframe.Shape
    val second = shape.copy(identity = factory.shapeWireframe(factory.layer(window, "second")))
    val added = shape.copy(identity = factory.shapeWireframe(factory.layer(window, "added")))
    val previousWireframes = if (reorder) listOf(shape, second) else listOf(shape)
    val currentWireframes = (
        previousWireframes.takeUnless { remove }.orEmpty() + listOfNotNull(added.takeIf { add })
        ).let { if (reorder) it.reversed() else it }
    val previous = snapshot.copy(
        layers = listOf(layer.copy(children = previousWireframes.map { CapturedChild.Wireframe(it.identity) })),
        wireframes = previousWireframes
    )
    val children = currentWireframes.map { CapturedChild.Wireframe(it.identity) }
    val current = previous.copy(
        timestamp = previous.timestamp + 1L,
        layers = listOf(layer.copy(children = children)),
        wireframes = currentWireframes
    )
    return MutationContractFixture(
        previous = previous,
        current = current,
        expected = CapturedMutationSet(
            timestamp = current.timestamp,
            scope = scope,
            updates = CapturedChange.Set(
                listOf(CapturedLayerUpdate(layer.identity, children = CapturedChange.Set(children)))
            )
        )
    )
}

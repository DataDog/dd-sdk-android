/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.sessionreplay.internal.recorder.Node
import com.datadog.android.sessionreplay.model.MobileSegment
import java.util.ArrayDeque
import java.util.IdentityHashMap

internal class NodeFlattener(private val wireframeUtils: WireframeUtils = WireframeUtils()) {

    internal fun flattenNode(root: Node): List<MobileSegment.Wireframe> {
        val stack = ArrayDeque<Node>()
        val list = ArrayList<MobileSegment.Wireframe>()
        // Siblings share one parents list instance, so the parents intersection is resolved once per sibling group.
        val parentsBoundsCache = IdentityHashMap<List<MobileSegment.Wireframe>, WireframeBounds?>()
        stack.push(root)
        while (stack.isNotEmpty()) {
            val node = stack.pop()
            val parentsBounds = parentsBoundsCache.getOrPut(node.parents) {
                wireframeUtils.resolveParentsBounds(node.parents)
            }
            for (wireframe in node.wireframes.toList()) {
                val clip = wireframeUtils.resolveWireframeClip(wireframe, parentsBounds)
                val withClip = wireframe.copy(clip = clip)
                list.add(node.heatmapIdentifier?.let { withClip.copyWithPermanentId(it.rawValue) } ?: withClip)
            }
            // Children are a LinkedList: iterate a reversed view instead of indexing, which is O(K²).
            for (child in node.children.asReversed()) {
                stack.push(child)
            }
        }
        return filterOutInvalidWireframes(list)
    }

    private fun filterOutInvalidWireframes(wireframes: List<MobileSegment.Wireframe>): List<MobileSegment.Wireframe> {
        // Resolve after clipping and keep this cache local to the pass: wireframe IDs are reused between snapshots.
        val resolvedWireframes = wireframes.map { wireframeUtils.resolveWireframe(it) }
        val opaqueCoverers = OpaqueCoverers()
        val isKept = BooleanArray(resolvedWireframes.size)
        // Walk from the top-most wireframe down, so each one is checked against the opaque wireframes drawn above it.
        for (index in resolvedWireframes.indices.reversed()) {
            val wireframe = resolvedWireframes[index]
            val isCovered = wireframeUtils.checkWireframeIsCovered(wireframe, opaqueCoverers)
            isKept[index] = wireframeUtils.checkWireframeIsValid(wireframe) && !isCovered
        }
        return resolvedWireframes.filterIndexed { index, _ -> isKept[index] }.map { it.wireframe }
    }
}

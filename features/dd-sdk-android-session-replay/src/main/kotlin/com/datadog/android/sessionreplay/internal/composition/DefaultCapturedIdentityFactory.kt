/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentityKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframeKind
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import java.util.Locale

/**
 * Added to every raw layer replay id so that layer wire ids always land above the Int range
 * (`[1L shl 31, (1L shl 32) - 1]` given the generator wraps at [Int.MAX_VALUE]) - outside the range
 * an unshifted web-view slotId can occupy - while staying below `1L shl 32`, so
 * [DefaultCapturedIdentityFactory.createNamespacedWireframeIdentity]'s
 * `(wireframeKind.wireIdNamespace shl 32) or owner.wireId` still composes cleanly against a layer
 * owner. See [CapturedWireframeKind.WEB_VIEW].
 */
internal const val LAYER_ID_OFFSET = 1L shl 31

/**
 * Shared across every [DefaultCapturedIdentityFactory] instance that doesn't get its own generator
 * injected, so two factories minting layer identities at the same time (e.g. one per window or per
 * RUM view scope) never hand out the same raw id. A factory-local, freshly-constructed generator
 * would restart from 0 every time and collide with any other instance's ids.
 */
private val SHARED_REPLAY_ID_GENERATOR: CapturedReplayIdGenerator = AutoIncrementingCapturedReplayIdGenerator()

internal class DefaultCapturedIdentityFactory(
    override val scope: RumViewIdentityScope,
    private val replayIdGenerator: CapturedReplayIdGenerator = SHARED_REPLAY_ID_GENERATOR,
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) : CapturedIdentityFactory {

    // Traversal uses this factory on the UI thread; screen-root construction can finish on a worker.
    private val lock = Any()
    private val identities = mutableMapOf<IdentityKey, CapturedIdentity>()
    private val identitiesInUse = mutableSetOf<IdentityKey>()

    /** Keep the preceding attempt's identities until traversal can observe the current tree. */
    fun beginCapture() {
        synchronized(lock) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Owned map keys; predicate only reads kind and set membership.
            identities.keys.removeAll { it.kind != CapturedIdentityKind.SCREEN_ROOT && it !in identitiesInUse }
            identitiesInUse.clear()
        }
    }

    override fun screenRoot(): CapturedIdentity =
        createLayerIdentity(CapturedIdentityKind.SCREEN_ROOT, emptyList(), SCREEN_ROOT_LOCAL_ID)

    override fun window(windowId: String): CapturedIdentity =
        createLayerIdentity(CapturedIdentityKind.WINDOW, emptyList(), windowId)

    override fun view(window: CapturedIdentity, viewId: String): CapturedIdentity {
        validateOwner(window, CapturedIdentityKind.WINDOW)
        return createLayerIdentity(CapturedIdentityKind.VIEW, window.path(), viewId)
    }

    override fun composeHost(window: CapturedIdentity, hostId: String): CapturedIdentity {
        validateOwner(window, CapturedIdentityKind.WINDOW)
        return createLayerIdentity(CapturedIdentityKind.COMPOSE_HOST, window.path(), hostId)
    }

    override fun composeNode(host: CapturedIdentity, nodeId: String): CapturedIdentity {
        // Decomposers also nest synthetic layers (clips, borders, drawings) under their own nodes.
        val owner = if (host.kind == CapturedIdentityKind.COMPOSE_NODE) null else CapturedIdentityKind.COMPOSE_HOST
        validateOwner(host, owner)
        return createLayerIdentity(CapturedIdentityKind.COMPOSE_NODE, host.path(), nodeId)
    }

    override fun layer(owner: CapturedIdentity, layerId: String): CapturedIdentity {
        validateLayerOwner(owner)
        return createLayerIdentity(CapturedIdentityKind.LAYER, owner.path(), layerId)
    }

    override fun shapeWireframe(owner: CapturedIdentity): CapturedIdentity {
        validateLayerOwner(owner)
        return createNamespacedWireframeIdentity(owner, CapturedWireframeKind.SHAPE)
    }

    override fun textWireframe(owner: CapturedIdentity): CapturedIdentity {
        validateLayerOwner(owner)
        return createNamespacedWireframeIdentity(owner, CapturedWireframeKind.TEXT)
    }

    override fun imageWireframe(owner: CapturedIdentity): CapturedIdentity {
        validateLayerOwner(owner)
        return createNamespacedWireframeIdentity(owner, CapturedWireframeKind.IMAGE)
    }

    override fun placeholderWireframe(owner: CapturedIdentity): CapturedIdentity {
        validateLayerOwner(owner)
        return createNamespacedWireframeIdentity(owner, CapturedWireframeKind.PLACEHOLDER)
    }

    override fun embeddedContentWireframe(owner: CapturedIdentity): CapturedIdentity =
        createNamespacedWireframeIdentity(owner, CapturedWireframeKind.EMBEDDED_CONTENT)

    override fun webViewWireframe(owner: CapturedIdentity, slotId: Long): CapturedIdentity {
        validateLayerOwner(owner)
        return createIdentity(
            kind = CapturedIdentityKind.WIREFRAME,
            wireframeKind = CapturedWireframeKind.WEB_VIEW,
            namespace = owner.path(),
            localId = slotId.toString(),
            wireId = slotId
        )
    }

    private fun createLayerIdentity(
        kind: CapturedIdentityKind,
        namespace: List<String>,
        localId: String
    ): CapturedIdentity {
        val key = IdentityKey(kind, null, namespace.toList(), localId)
        // Offset, not namespace-shifted - see LAYER_ID_OFFSET's KDoc for why.
        return getOrCreateIdentity(key) { LAYER_ID_OFFSET + replayIdGenerator.next() }
    }

    // Callers validate owner themselves before delegating here - see e.g. shapeWireframe() -
    // matching the convention every other identity-builder in this class follows.
    private fun createNamespacedWireframeIdentity(
        owner: CapturedIdentity,
        wireframeKind: CapturedWireframeKind
    ): CapturedIdentity = createIdentity(
        kind = CapturedIdentityKind.WIREFRAME,
        wireframeKind = wireframeKind,
        namespace = owner.path(),
        localId = wireframeKind.name,
        wireId = (wireframeKind.wireIdNamespace shl NAMESPACE_SHIFT) or owner.wireId
    )

    private fun createIdentity(
        kind: CapturedIdentityKind,
        wireframeKind: CapturedWireframeKind,
        namespace: List<String>,
        localId: String,
        wireId: Long
    ): CapturedIdentity = getOrCreateIdentity(
        IdentityKey(kind, wireframeKind, namespace.toList(), localId)
    ) { wireId }

    // wireId is a closure, not a plain Long, so a side-effecting generator call (see
    // createLayerIdentity) is only ever invoked on an actual cache miss, matching what the old
    // manual identities[key] ?: ... check gave us for free.
    private fun getOrCreateIdentity(key: IdentityKey, wireId: () -> Long): CapturedIdentity =
        synchronized(lock) {
            identitiesInUse += key
            @Suppress("UnsafeThirdPartyFunctionCall") // plain MutableMap.getOrPut, non-null key/value, cannot throw
            identities.getOrPut(key) {
                CapturedIdentity(
                    scope = scope,
                    kind = key.kind,
                    wireframeKind = key.wireframeKind,
                    namespace = key.namespace,
                    localId = key.localId,
                    wireId = wireId()
                )
            }
        }

    // These checks guard against programmer-only misuse of the internal identity factory. They
    // must never throw: a bug tripping them would otherwise crash the host application, so any
    // violation is reported to the maintainer telemetry instead and construction proceeds.
    private fun validateLayerOwner(owner: CapturedIdentity) {
        validateOwner(owner)
        if (owner.kind == CapturedIdentityKind.WIREFRAME) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { INVALID_LAYER_OWNER_MESSAGE }
            )
        }
    }

    private fun validateOwner(
        owner: CapturedIdentity,
        expectedKind: CapturedIdentityKind? = null
    ) {
        if (owner.scope != scope) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { WRONG_OWNER_SCOPE_MESSAGE }
            )
        }
        if (expectedKind != null && owner.kind != expectedKind) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { WRONG_OWNER_KIND_MESSAGE.format(Locale.US, expectedKind) }
            )
        }
    }

    private data class IdentityKey(
        val kind: CapturedIdentityKind,
        val wireframeKind: CapturedWireframeKind?,
        val namespace: List<String>,
        val localId: String
    )

    private companion object {
        const val INVALID_LAYER_OWNER_MESSAGE = "Identity owner must be a captured layer."
        const val WRONG_OWNER_SCOPE_MESSAGE = "Identity owner belongs to a different RUM view scope."
        const val WRONG_OWNER_KIND_MESSAGE = "Identity owner must be a %s."
        const val SCREEN_ROOT_LOCAL_ID = "screen"
        const val NAMESPACE_SHIFT = 32
    }
}

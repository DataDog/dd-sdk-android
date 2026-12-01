/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.compose

/**
 * Shared contract for tagging Jetpack Compose nodes across SDK modules (such as Session Replay
 * and Compose tracing) without introducing a Gradle dependency between them.
 */
object ComposeTag {

    /**
     * Semantics property name used to store the Compose tag string on a semantics node.
     */
    const val SEMANTICS_PROPERTY_NAME: String = "_dd_compose_tag"

    /**
     * Namespace prefix prepended to a Compose tag when building a cross-signal `permanentId`.
     */
    const val PERMANENT_ID_PREFIX: String = "compose:"

    /**
     * Builds the cross-signal `permanentId` for a composable tagged with [tag].
     *
     * @param tag the caller-chosen identifier for the composable.
     * @return the namespaced permanent identifier (`compose:<tag>`).
     */
    fun permanentId(tag: String): String = "$PERMANENT_ID_PREFIX$tag"
}

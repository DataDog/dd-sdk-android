/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.content.res.Resources
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import com.datadog.android.sessionreplay.recorder.resources.DefaultDrawableCopier
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier

internal class UnderlineDrawableCopier(
    private val delegate: DrawableCopier,
    state: IntArray,
    private val colorFilter: ColorFilter?
) : DrawableCopier {

    private val state = state.copyOf()

    override fun copy(originalDrawable: Drawable, resources: Resources): Drawable? {
        val copy = delegate.copy(originalDrawable, resources)
        if (copy != null && delegate is DefaultDrawableCopier) {
            // A nine-patch clone starts with the default state and its paint has no instance color filter.
            copy.setState(state)
            if (colorFilter != null) {
                copy.colorFilter = colorFilter
            }
        }
        return copy
    }

    fun resourceKey(drawable: Drawable, height: Int): String {
        val drawableIdentity = System.identityHashCode(drawable)
        val stateHash = state.contentHashCode()
        val filterIdentity = System.identityHashCode(colorFilter)
        return "text-field-underline-$drawableIdentity-$height-$stateHash-$filterIdentity"
    }

    fun matches(other: UnderlineDrawableCopier): Boolean {
        val sameDelegate = delegate === other.delegate ||
            (delegate is DefaultDrawableCopier && other.delegate is DefaultDrawableCopier)
        return sameDelegate && state.contentEquals(other.state) && colorFilter === other.colorFilter
    }
}

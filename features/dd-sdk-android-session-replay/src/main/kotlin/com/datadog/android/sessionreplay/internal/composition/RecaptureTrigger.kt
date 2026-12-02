/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

/**
 * Asks for a new capture outside the normal draw-triggered flow, so that captures that would now
 * resolve differently are taken again without waiting for the next unrelated redraw.
 * [PixelFallbackSnapshotProcessor] uses it when a result that came too late for its own capture is
 * remembered, and when the captures that the detector turned away for want of a slot can get another
 * turn. [DetectionAdmission] uses it when pixels that it turned away stay on a screen that does not
 * change.
 */
internal fun interface RecaptureTrigger {
    fun requestRecapture()
}

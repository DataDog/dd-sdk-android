/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

/**
 * Controls whether the client honors the subject's `dd_experimentation_opt_out_at` attribute.
 * In enabled modes, assignments are unavailable until they match the requested evaluation context.
 * This also applies at startup and to subjects without the timestamp attribute.
 * Resolutions return application defaults with PROVIDER_NOT_READY while matching assignments are unavailable.
 *
 * The timestamp uses `YYYY-MM-DDTHH:mm:ss`, optional fractional seconds, and `Z` or a numeric `±HH:mm` offset.
 * Years are `0000` through `9999`, before and after UTC normalization. Lowercase `t` and `z` are accepted.
 * Fractions beyond nine digits are truncated. Leap seconds, invalid dates, whitespace and named time zones are
 * rejected. Provide the stored opt-out time of the subject; do not replace it with the current time.
 *
 * The SDK uses a response only when the backend acknowledges the requested mode and cutoff. A custom flag
 * endpoint must keep `data.attributes.evaluation_options` in requests and responses. Without the acknowledgement,
 * resolutions return defaults with PROVIDER_NOT_READY until a later context update succeeds; the SDK does not
 * retry automatically. Each mode keeps a separate disk cache. Changing the mode does not delete the cache of
 * another mode, so a return to [DISABLED] can serve an older snapshot until a context update replaces it.
 */
enum class ExperimentationOptOutMode {
    /** Ignores the opt-out attribute. This is the default. */
    DISABLED,

    /**
     * A valid timestamp excludes the subject immediately from experiment allocations.
     * A future timestamp also takes effect immediately. Omit the attribute to permit experimentation.
     * An invalid timestamp returns application defaults with an INVALID_CONTEXT error.
     * This does not suppress evaluation telemetry.
     */
    IMMEDIATE,

    /**
     * Excludes experiment allocations activated at or after the subject's opt-out timestamp.
     * Experiment allocations without an activation timestamp are also excluded. Earlier experiments continue.
     * Omit the attribute to permit experimentation. Invalid timestamps return INVALID_CONTEXT.
     * This does not suppress evaluation telemetry.
     */
    FUTURE_EXPERIMENTS_ONLY
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/** A pinned test root of the padded base64 DER [root], with its computed anchor (empty if it does not parse). */
internal fun pinnedRoot(root: String): PinnedRoot = PinnedRoot(root, ResponseSigningTrustRoots.anchor(root).orEmpty())

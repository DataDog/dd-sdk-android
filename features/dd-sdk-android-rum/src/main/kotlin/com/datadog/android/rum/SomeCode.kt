/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum

import com.datadog.android.SomeApi

private fun foo(api: SomeApi) {
    val (x, y) = api
    api.component2()
    api.copy(x = 1, y = 2)
}

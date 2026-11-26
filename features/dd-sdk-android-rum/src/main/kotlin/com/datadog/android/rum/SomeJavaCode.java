/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum;

import com.datadog.android.SomeApi;

public class SomeJavaCode {
    public static void bar(SomeApi api) {
        api.copy$dd_sdk_android_core()
    }
}

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.consumer;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public final class ConsumerRulesTest {
    @Test
    public void M_preserve_protection_matching_W_startActivitySync() {
        // Given
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent().setClassName(
                instrumentation.getTargetContext().getPackageName(),
                "com.datadog.android.sessionreplay.consumer.ConsumerActivity"
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        // When
        Activity activity = instrumentation.startActivitySync(intent);
        try {
            instrumentation.waitForIdleSync();

            // Then
            instrumentation.runOnMainSync(() ->
                    assertEquals("true:false:false", activity.getWindow().getDecorView().getTag())
            );
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}

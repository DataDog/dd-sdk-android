/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.consumer;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;

import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.insets.ColorProtection;
import androidx.core.view.insets.ProtectionLayout;

import com.datadog.android.sessionreplay.internal.recorder.AndroidXProtectionViewMatcher;

import java.util.Collections;

public final class ConsumerActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ProtectionLayout root = new ProtectionLayout(
                this,
                Collections.singletonList(new ColorProtection(WindowInsetsCompat.Side.TOP, Color.TRANSPARENT))
        );
        setContentView(root);
        root.post(() -> {
            // Use AndroidX's own child and tag; clearing its drawable supplies the empty-view case.
            View protection = root.getChildAt(0);
            protection.setBackground(null);
            AndroidXProtectionViewMatcher matcher = new AndroidXProtectionViewMatcher();
            boolean emptyProtection = matcher.isEmptyProtectionView(protection);

            protection.setBackground(new ColorDrawable(Color.RED));
            boolean decoratedProtection = matcher.isEmptyProtectionView(protection);

            View content = new View(this);
            content.setTag(new Object());
            root.addView(content);
            boolean applicationContent = matcher.isEmptyProtectionView(content);

            getWindow().getDecorView().setTag(
                    emptyProtection + ":" + decoratedProtection + ":" + applicationContent
            );
        });
    }
}

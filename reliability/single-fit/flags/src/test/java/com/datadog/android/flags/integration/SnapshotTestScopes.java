/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration;

import com.datadog.android.api.InternalLogger;
import com.datadog.android.api.feature.Feature;
import com.datadog.android.api.feature.FeatureScope;
import com.datadog.android.api.storage.EventBatchWriter;
import com.datadog.android.core.internal.ContextProvider;
import com.datadog.android.core.internal.CoreFeature;
import com.datadog.android.core.internal.SdkFeature;
import com.datadog.android.core.internal.persistence.AsyncEventWriteScope;
import com.datadog.android.internal.profiler.BenchmarkSdkUploads;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

// The production scopes are JVM-visible but internal to the core Kotlin module.
final class SnapshotTestScopes {
    private SnapshotTestScopes() {}

    static FeatureScope contextScope(Feature feature, ThreadPoolExecutor executor, InternalLogger logger) {
        CoreFeature core = mock(CoreFeature.class, CALLS_REAL_METHODS);
        core.contextExecutorService = executor;
        return new SdkFeature(core, mock(ContextProvider.class), feature, logger, mock(BenchmarkSdkUploads.class));
    }

    static Function1<Function1<? super EventBatchWriter, ? extends Unit>, Unit> writeScope(
            Executor executor, EventBatchWriter writer, InternalLogger logger) {
        return new AsyncEventWriteScope(executor, writer, new Object(), Feature.FLAGS_FEATURE_NAME, logger);
    }
}

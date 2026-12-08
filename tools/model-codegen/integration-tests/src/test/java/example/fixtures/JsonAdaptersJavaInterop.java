/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures;

final class JsonAdaptersJavaInterop {
    static ExternalHolder external() {
        ExternalHolder source = new ExternalHolder(new AdapterShared("java original"));
        return ExternalHolderJsonAdapter.fromJson(ExternalHolderJsonAdapter.toJson(source).toString());
    }

    static AdapterSharedImpl generated() {
        AdapterSharedImpl source = new AdapterSharedImpl.Builder("java generated").build();
        return AdapterSharedImpl.JsonAdapter.fromJson(AdapterSharedImpl.JsonAdapter.toJson(source).toString());
    }
}

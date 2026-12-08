/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures;

final class JsonJavaInterop {
    static StableChild ordinary() {
        StableChild source = new StableChild.Builder("java child").build();
        return StableChild.fromJson(source.toJson().toString());
    }

    static StableEvent.Details nested() {
        StableEvent.Details source = new StableEvent.Details.Builder(42L).build();
        return StableEvent.Details.fromJsonObject(source.toJson().getAsJsonObject());
    }

    static EventImpl.State enumValue() {
        return EventImpl.State.fromJson(EventImpl.State.OK.toJson().toString());
    }

    static EventImpl.Path unionValue() {
        EventImpl.Path source = new EventImpl.Path.Text.Builder("java union").build();
        return EventImpl.Path.fromJsonElement(source.toJson());
    }

    static EmptyEvent objectValue() {
        return EmptyEvent.fromJson(EmptyEvent.INSTANCE.toJson().toString());
    }
}

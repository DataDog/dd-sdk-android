/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.builder;

import java.util.Collections;

final class BuilderJavaInterop {
    static BuilderOnlyTemplateImpl create() {
        BuilderOnlyTemplateImpl.Details details = new BuilderOnlyTemplateImpl.Details.Builder(
                1, Collections.emptyList())
                .setCount(2)
                .setTags(Collections.singletonList("java"))
                .build();
        return new BuilderOnlyTemplateImpl.Builder(details, "Initial", true)
                .setDisplayName("Java")
                .setEnabled(false)
                .setNote("From Java")
                .build();
    }
}

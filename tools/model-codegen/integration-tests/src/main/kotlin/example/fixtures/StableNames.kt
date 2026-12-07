/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.GenerateBuilder
import com.datadog.android.model.codegen.annotations.GenerateJson
import com.datadog.android.model.codegen.annotations.JsonValue

@GenerateBuilder(name = "StableChild")
@GenerateJson
private class StableChildSpec(val value: String)

@GenerateBuilder(name = "StableEvent")
@GenerateJson
private class StableEventSpec(
    val child: StableChildSpec,
    val children: Map<String, List<StableChildSpec>>,
    val details: Details,
    val choice: Choice
) {
    class Details(val id: Long)

    sealed interface Choice {
        class Text(@JsonValue val item: String) : Choice
        class Nested(val details: Details) : Choice
    }
}

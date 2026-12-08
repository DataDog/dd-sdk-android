/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.JsonAdapter
import com.datadog.android.model.codegen.annotations.JsonConstant
import com.datadog.android.model.codegen.annotations.JsonEnumValue
import com.datadog.android.model.codegen.annotations.JsonName
import com.datadog.android.model.codegen.annotations.JsonValue
import com.datadog.android.model.codegen.annotations.ModelCodegen

@JsonAdapter
@ConsistentCopyVisibility
internal data class ExternalEvent internal constructor(
    @JsonConstant("\"external\"") val type: String,
    @JsonName("event_id") val id: String,
    val details: Details,
    val state: State,
    val paths: List<Path>,
    @AdditionalProperties val extras: Map<String, Any?>
) {
    data class Details(
        val name: String,
        @AdditionalProperties val measurements: Map<String, Long>
    )

    enum class State {
        @JsonEnumValue("\"wire-ready\"")
        READY,

        @JsonEnumValue("\"wire-done\"")
        DONE
    }

    sealed interface Path {
        data class Text(@JsonValue val item: String) : Path
        data class Index(@JsonValue val item: Long) : Path
    }
}

@ModelCodegen(json = true, builder = true)
internal data class AdapterShared(val value: String)

@JsonAdapter
internal data class ExternalHolder(val child: AdapterShared)

@JsonAdapter
class ExternalToken(val value: String)

@ModelCodegen(json = true, builder = true, name = "GeneratedWithExternal")
private class GeneratedWithExternalSpec(val token: ExternalToken)

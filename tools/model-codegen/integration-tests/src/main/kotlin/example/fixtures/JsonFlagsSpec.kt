/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(json = true, builder = true, name = "JsonOwner")
private class JsonOwnerSpec(val child: JsonChildSpec)

@ModelCodegen(json = true, name = "JsonChild", constructorVisibility = ConstructorVisibility.PUBLIC)
private class JsonChildSpec(val value: String)

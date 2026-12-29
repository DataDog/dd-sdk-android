/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.network.graphql

import com.apollographql.apollo.api.Adapter
import com.apollographql.apollo.api.CompiledField
import com.apollographql.apollo.api.CustomScalarAdapters
import com.apollographql.apollo.api.ObjectType
import com.apollographql.apollo.api.Query
import com.apollographql.apollo.api.http.HttpRequest
import com.apollographql.apollo.api.http.HttpResponse
import com.apollographql.apollo.api.json.JsonReader
import com.apollographql.apollo.api.json.JsonWriter
import com.apollographql.apollo.network.http.HttpEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer

/** A minimal Apollo transport over Cronet. The SDK doesn't publish one. */
internal class CronetHttpEngine(private val client: CronetGraphQLClient) : HttpEngine {

    override suspend fun execute(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        val body = Buffer().also { request.body?.writeTo(it) }.readByteArray()
        val response = client.start(
            url = request.url,
            headers = request.headers.associate { it.name to it.value },
            body = body
        ).get()
        HttpResponse.Builder(response.info.httpStatusCode)
            .body(Buffer().write(response.body))
            .build()
    }
}

/** What the Apollo compiler would generate for `query UserQuery($id: ID!) { user }`. */
internal class UserQuery(private val id: String) : Query<UserQuery.Data> {

    override fun id(): String = "user-query"

    override fun document(): String = DOCUMENT

    override fun name(): String = NAME

    override fun serializeVariables(
        writer: JsonWriter,
        customScalarAdapters: CustomScalarAdapters,
        withDefaultValues: Boolean
    ) {
        writer.name("id")
        writer.value(id)
    }

    override fun adapter(): Adapter<Data> = object : Adapter<Data> {
        override fun fromJson(reader: JsonReader, customScalarAdapters: CustomScalarAdapters): Data {
            var user: String? = null
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() == "user") user = reader.nextString() else reader.skipValue()
            }
            reader.endObject()
            return Data(user)
        }

        override fun toJson(writer: JsonWriter, customScalarAdapters: CustomScalarAdapters, value: Data) = Unit
    }

    override fun rootField(): CompiledField =
        CompiledField.Builder(name = "data", type = ObjectType.Builder("Query").build()).build()

    data class Data(val user: String?) : Query.Data

    companion object {
        const val NAME = "UserQuery"
        const val DOCUMENT = "query UserQuery(\$id: ID!) { user }"
    }
}

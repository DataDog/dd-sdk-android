/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.utils.graphql

import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.internal.utils.toBase64
import com.datadog.android.rum.model.ResourceEvent
import fr.xgouchet.elmyr.Forge
import org.json.JSONArray
import org.json.JSONObject

/**
 * The GraphQL cases every network instrumentation must report in the same way.
 *
 * The expected values are built from the forged inputs, not with the SDK code which extracts them.
 */
@Suppress("MagicNumber", "TooManyFunctions")
enum class GraphQLScenario(private val forgeExchange: Forge.() -> GraphQLExchange) {

    // region operations

    QUERY({ exchange(operation(type = ResourceEvent.OperationType.QUERY)) }),
    MUTATION({ exchange(operation(type = ResourceEvent.OperationType.MUTATION)) }),
    OPERATION_WITHOUT_VARIABLES({ exchange(operation(variables = null)) }),
    OPERATION_WITH_PAYLOAD({ exchange(operation(payload = aDocument())) }),
    OPERATION_WITH_NON_ASCII_CHARACTERS({
        exchange(operation(name = aNonAsciiString(), variables = aNonAsciiString(), payload = aNonAsciiString()))
    }),
    OPERATION_WITH_PAYLOAD_OVER_30_KB({
        val payload = anAlphabeticalString(size = anInt(PAYLOAD_LIMIT_BYTES + 1, PAYLOAD_LIMIT_BYTES + 5_000))
        val operation = operation(payload = payload)
        exchange(operation).withExpected { it.copy(payload = payload.take(PAYLOAD_LIMIT_BYTES)) }
    }),
    OPERATION_WITHOUT_NAME({ exchange(operation(name = null)) }),

    // Recorded as is: the whole graphql block is dropped.
    OPERATION_WITHOUT_TYPE({ exchange(operation(type = null), errors = someErrors()) }),

    REQUEST_WITHOUT_GRAPHQL_HEADERS({
        exchange(Operation(type = null, name = null, variables = null, payload = null), errors = someErrors())
    }),

    // endregion

    // region errors

    ONE_ERROR({ exchange(errors = listOf(error())) }),
    SEVERAL_ERRORS({ exchange(errors = aList(size = anInt(2, 10)) { error() }) }),
    ERROR_WITH_ROOT_CODE({ exchange(errors = listOf(error(rootCode = aCode(), extensionsCode = null))) }),
    ERROR_WITH_EXTENSIONS_CODE({ exchange(errors = listOf(error(rootCode = null, extensionsCode = aCode()))) }),
    ERROR_WITH_BOTH_CODES({ exchange(errors = listOf(error(rootCode = aCode(), extensionsCode = aCode()))) }),
    ERROR_WITHOUT_CODE({ exchange(errors = listOf(error(rootCode = null, extensionsCode = null))) }),
    ERROR_WITH_PATH_AND_LOCATIONS({
        exchange(
            errors = listOf(
                error(
                    path = aList { if (aBool()) anAlphabeticalString() else anInt(min = 0) },
                    locations = aList { anInt(min = 1) to anInt(min = 1) }
                )
            )
        )
    }),
    ERROR_IN_JSON({ exchange(errors = someErrors(), contentType = HttpSpec.ContentType.APPLICATION_JSON) }),
    ERROR_IN_GRAPHQL_JSON({ exchange(errors = someErrors(), contentType = "application/graphql+json") }),
    ERROR_IN_GRAPHQL_RESPONSE_JSON({
        exchange(errors = someErrors(), contentType = "application/graphql-response+json")
    }),
    ERROR_IN_JSON_WITH_CHARSET({
        exchange(
            errors = listOf(error(message = aNonAsciiString())),
            contentType = "${aJsonContentType()}; charset=utf-8"
        )
    }),
    ERROR_IN_GZIPPED_RESPONSE({ exchange(errors = someErrors()).copy(isGzipped = true) }),
    ERROR_IN_CLIENT_ERROR_RESPONSE({
        exchange(errors = someErrors()).copy(statusCode = anElementFrom(400, 403, 404, 422, 429))
    }),
    ERROR_IN_SERVER_ERROR_RESPONSE({
        exchange(errors = someErrors()).copy(statusCode = anElementFrom(500, 501, 502, 504))
    }),
    ERROR_IN_RESPONSE_OF_512_KB({
        val exchange = exchange(errors = someErrors())
        val data = JSONObject().put("padding", "")
        val response = JSONObject(exchange.responseBody).put(DATA_KEY, data)
        val paddingSize = BODY_LIMIT_BYTES - response.toString().toByteArray().size
        data.put("padding", anAlphabeticalString(size = paddingSize))
        exchange.copy(responseBody = response.toString())
    }),

    // Recorded as is: one error without a message drops all of them.
    ERROR_WITHOUT_MESSAGE({
        exchange(errors = someErrors() + error(message = null)).withoutExpectedErrors()
    }),

    // endregion

    // region no errors reported

    RESPONSE_WITHOUT_ERRORS({ exchange() }),
    RESPONSE_WITH_EMPTY_ERRORS({
        exchange().copy(responseBody = aResponse().put(ERRORS_KEY, JSONArray()).toString())
    }),
    RESPONSE_WITH_NULL_ERRORS({
        exchange().copy(responseBody = aResponse().put(ERRORS_KEY, JSONObject.NULL).toString())
    }),
    RESPONSE_WITH_ERRORS_INSIDE_OF_DATA({
        val data = JSONObject().put(ERRORS_KEY, someErrors().toJsonArray())
        exchange().copy(responseBody = JSONObject().put(DATA_KEY, data).toString())
    }),
    RESPONSE_WITH_MALFORMED_JSON({
        val exchange = exchange(errors = someErrors())
        exchange.copy(responseBody = exchange.responseBody.dropLast(1)).withoutExpectedErrors()
    }),
    RESPONSE_NOT_IN_JSON({
        exchange(
            errors = someErrors(),
            contentType = anElementFrom("text/html", HttpSpec.ContentType.TEXT_PLAIN, "application/xml")
        ).withoutExpectedErrors()
    }),
    RESPONSE_WITH_SERVER_SENT_EVENTS({
        val exchange = exchange(errors = someErrors(), contentType = HttpSpec.ContentType.TEXT_EVENT_STREAM)
        exchange.copy(responseBody = "event: next\ndata: ${exchange.responseBody}\n\n").withoutExpectedErrors()
    }),

    // Recorded as is, see RUM-21145: only the first 512 KB are read, and they are not a valid JSON.
    RESPONSE_OVER_512_KB({
        val errors = someErrors().toJsonArray()
        val data = JSONObject().put(anAlphabeticalString(), anAlphabeticalString(size = BODY_LIMIT_BYTES))
        exchange(errors = someErrors())
            .copy(responseBody = """{"$ERRORS_KEY":$errors,"$DATA_KEY":$data}""")
            .withoutExpectedErrors()
    });

    // endregion

    /** Builds a new random exchange for this scenario. */
    fun create(forge: Forge): GraphQLExchange = forge.forgeExchange()
}

private const val PAYLOAD_LIMIT_BYTES = 30 * 1024
private const val BODY_LIMIT_BYTES = 512 * 1024
private const val DATA_KEY = "data"
private const val ERRORS_KEY = "errors"

private data class Operation(
    val type: ResourceEvent.OperationType?,
    val name: String?,
    val variables: String?,
    val payload: String?
)

private data class Error(
    val message: String?,
    val rootCode: String?,
    val extensionsCode: String?,
    val path: List<Any>?,
    val locations: List<Pair<Int, Int>>?
)

private fun Forge.exchange(
    operation: Operation = operation(),
    errors: List<Error> = emptyList(),
    contentType: String = aJsonContentType()
) = GraphQLExchange(
    requestHeaders = operation.toHeaders(),
    requestBody = JSONObject().put("query", aDocument()).toString(),
    statusCode = HttpSpec.StatusCode.OK,
    contentType = contentType,
    responseBody = aResponse().apply { if (errors.isNotEmpty()) put(ERRORS_KEY, errors.toJsonArray()) }.toString(),
    isGzipped = false,
    expectedGraphQL = operation.type?.let { type ->
        ResourceEvent.Graphql(
            operationType = type,
            operationName = operation.name,
            variables = operation.variables,
            payload = operation.payload,
            errorCount = errors.size.toLong().takeIf { it > 0 },
            errors = errors.takeIf { it.isNotEmpty() }?.map { it.toExpected() }
        )
    }
)

private fun Forge.operation(
    type: ResourceEvent.OperationType? =
        anElementFrom(ResourceEvent.OperationType.QUERY, ResourceEvent.OperationType.MUTATION),
    name: String? = anAlphabeticalString(),
    variables: String? = JSONObject().put(anAlphabeticalString(), anAlphabeticalString()).toString(),
    payload: String? = null
) = Operation(type = type, name = name, variables = variables, payload = payload)

private fun Forge.error(
    message: String? = anAsciiString(),
    rootCode: String? = aNullable { aCode() },
    extensionsCode: String? = aNullable { aCode() },
    path: List<Any>? = null,
    locations: List<Pair<Int, Int>>? = null
) = Error(
    message = message,
    rootCode = rootCode,
    extensionsCode = extensionsCode,
    path = path,
    locations = locations
)

private fun Forge.someErrors() = aList(size = anInt(1, 5)) { error() }

private fun Forge.aJsonContentType() = anElementFrom(
    HttpSpec.ContentType.APPLICATION_JSON,
    "application/graphql+json",
    "application/graphql-response+json"
)

private fun Forge.aResponse() =
    JSONObject().put(DATA_KEY, JSONObject().put(anAlphabeticalString(), anAlphabeticalString()))

private fun Forge.aDocument() = "query ${anAlphabeticalString()} { ${anAlphabeticalString()} }"

private fun Forge.aCode() = aStringMatching("[A-Z]{3,10}_[A-Z]{3,10}")

private fun Forge.aNonAsciiString() =
    anAlphabeticalString() + anElementFrom("éüß", "Привет", "日本語", "🎉🚀") + anAlphabeticalString()

private fun Operation.toHeaders(): Map<String, String> = mapOf(
    GraphQLHeaders.DD_GRAPHQL_TYPE_HEADER to type?.name?.lowercase(),
    GraphQLHeaders.DD_GRAPHQL_NAME_HEADER to name,
    GraphQLHeaders.DD_GRAPHQL_VARIABLES_HEADER to variables,
    GraphQLHeaders.DD_GRAPHQL_PAYLOAD_HEADER to payload
).mapNotNull { (header, value) -> value?.let { header.headerValue to it.toBase64() } }.toMap()

private fun List<Error>.toJsonArray() = JSONArray(map { it.toJson() })

private fun Error.toJson() = JSONObject().apply {
    // put() ignores null values
    put("message", message)
    put("code", rootCode)
    put("extensions", extensionsCode?.let { JSONObject().put("code", it) })
    put("path", path?.let { JSONArray(it) })
    put(
        "locations",
        locations?.let { list ->
            JSONArray(list.map { (line, column) -> JSONObject().put("line", line).put("column", column) })
        }
    )
}

private fun Error.toExpected() = ResourceEvent.Error(
    message = message.orEmpty(),
    code = rootCode ?: extensionsCode,
    path = path?.map {
        if (it is Int) ResourceEvent.Path.Long(it.toLong()) else ResourceEvent.Path.String(it.toString())
    },
    locations = locations?.map { (line, column) -> ResourceEvent.Location(line.toLong(), column.toLong()) }
)

private fun GraphQLExchange.withExpected(update: (ResourceEvent.Graphql) -> ResourceEvent.Graphql) =
    copy(expectedGraphQL = expectedGraphQL?.let(update))

private fun GraphQLExchange.withoutExpectedErrors() = withExpected { it.copy(errorCount = null, errors = null) }

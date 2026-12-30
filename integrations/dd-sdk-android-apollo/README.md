# Datadog Integration for Apollo Kotlin

## Getting started

**Note:** The integration only supports Apollo version 4.

To include the integration for [Apollo Kotlin][1] in your project, add the
following to your application's `build.gradle.kts` file.

```kotlin
dependencies {
    implementation("com.datadoghq:dd-sdk-android-okhttp:<latest-version>")
    implementation("com.datadoghq:dd-sdk-android-rum:<latest-version>")
    implementation("com.datadoghq:dd-sdk-android-apollo:<latest-version>")
}
```

### Initial setup

1. Set up RUM monitoring with [Datadog Android RUM][2].
2. Set up OkHttp instrumentation with the [Datadog RUM SDK][3]. Both `configureDatadogInstrumentation()` and
   `DatadogInterceptor` report GraphQL operations and errors.

Add the Datadog interceptor to your Apollo Client setup:
 
```kotlin
val apolloClient = ApolloClient.Builder()
    .serverUrl([graphQLEndpoint])
    .addInterceptor(DatadogApolloInterceptor())
    .okHttpClient([okhttpClientConfiguration])
    .build()
```

This automatically adds Datadog headers to your GraphQL requests, allowing them to be tracked
by Datadog. The OkHttp instrumentation removes these headers before the request is sent to your server. Note that while `query` and `mutation` type operations are tracked, `subscription` operations are not.

**Note:** With `configureDatadogInstrumentation()`, the headers are removed only when `rumInstrumentationConfiguration` is provided. If it is `null` (APM only), the headers, including the operation variables and payload, are sent to your server. Don't add `DatadogApolloInterceptor` in this case.

#### Sending GraphQL payloads

GraphQL payload sending is disabled by default. To enable it, set the `sendGraphQLPayloads` flag in the `DatadogApolloInterceptor` constructor as follows:

```kotlin
DatadogApolloInterceptor(sendGraphQLPayloads = true)
```

**Note:** The payload includes the query document. If Apollo is configured not to generate it (`generateQueryDocument.set(false)`), requests are still tracked, but without the payload.

## Contributing

For details on contributing, read the 
[Contributing Guide](../../CONTRIBUTING.md).

## License

[Apache License, v2.0](../../LICENSE)

[1]: https://github.com/apollographql/apollo-kotlin
[2]: https://docs.datadoghq.com/real_user_monitoring/android/?tab=kotlin
[3]: https://docs.datadoghq.com/real_user_monitoring/android/advanced_configuration/?tab=kotlin#automatically-track-network-requests

# Datadog Tracing Integration for Jetpack Compose

## Getting Started

To include the Datadog tracing integration for [Jetpack Compose][1] in your project, add the
following to your application's `build.gradle.kts` file.

```kotlin
dependencies {
    implementation("com.datadoghq:dd-sdk-android-rum:<latest-version>")
    implementation("com.datadoghq:dd-sdk-android-trace:<latest-version>")
    implementation("com.datadoghq:dd-sdk-android-compose-trace:<latest-version>")
}
```

### Usage

This integration is currently marked with `@ExperimentalTraceApi` and may change in future
releases.

Wrap a screen with `DatadogFirstRenderRoot` and tag individual composables with `DatadogTrace`
to measure initial composition and first-draw intervals as an APM span waterfall linked to a
`firstRendered` RUM resource and RUM operation:

```kotlin
@OptIn(ExperimentalTraceApi::class)
@Composable
fun HomeScreen() {
    DatadogFirstRenderRoot(screenName = "HomeScreen") {
        DatadogTrace(tag = "header") {
            HeaderContent()
        }
    }
}
```

#### Annotation-Based Tracing (`@DatadogTrace`)

You can also annotate composable functions with `@DatadogTrace` instead of wrapping their body in
the `DatadogTrace` composable:

```kotlin
@OptIn(ExperimentalTraceApi::class)
@DatadogTrace(tag = "header")
@Composable
fun HeaderContent(modifier: Modifier = Modifier) {
    Text(text = "Welcome", modifier = modifier)
}
```

- `@DatadogTrace` requires a compatible Datadog Android Gradle Plugin (Kotlin Compiler Plugin) to
  rewrite annotated composables at compile time; without the compiler plugin it is a no-op.
- First-draw render tracing requires a `Modifier` that reaches a layout node.

When Session Replay for Compose (`dd-sdk-android-session-replay-compose`) is also enabled,
`DatadogTrace` tags its node with the shared Compose tag semantics property so Session Replay
stamps the matching `compose:<tag>` `permanentId` on the wireframe without requiring a direct
dependency between Compose tracing and Session Replay.

### Known Limitations

- **Back-dated `firstRendered` RUM resource and operation timestamps:** `RumMonitor.startResource`
  and `RumMonitor.startOperation` do not currently expose a public or internal-proxy timestamp
  parameter, so `FirstRenderController` back-dates both using `RumAttributes.INTERNAL_TIMESTAMP`
  (`"_dd.timestamp"`).

## Contributing

For details on contributing, read the
[Contributing Guide](../../CONTRIBUTING.md).

## License

[Apache License, v2.0](../../LICENSE)

[1]: https://developer.android.com/jetpack/compose

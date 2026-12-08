# Datadog Session Replay SDK for Android

See the dedicated [Datadog Android Session Replay documentation][1] to learn how to enable this feature for your application.

[1]: https://docs.datadoghq.com/real_user_monitoring/session_replay/mobile/setup_and_configuration/?tab=android

## Generated model experiment

Run the shared model generator from the repository root:

```sh
./gradlew :features:dd-sdk-android-session-replay:generateNewSessionReplayModels
```

Sources appear under `build/generated/generateNewSessionReplayModels` in this module,
in the `com.datadog.android.sessionreplay.model` package. The roots are
`NewMobileSegment`, `NewResourceHashesEntry`, and `NewResourceMetadata`, alongside
their nested types, builders, Kotlin factories, and public JSON methods. Serialize
with instance `toJson()` methods and parse with companion methods such as
`NewMobileSegment.fromJson(...)`; parsing methods also have `@JvmStatic` bridges.
These convenience methods delegate to each model's nested public `JsonAdapter`.
Android builds compile these sources automatically. The existing models and their
generation task remain in use by the SDK.

See the [shared generator guide](../../tools/model-codegen/README.md) for the
builder and JSON generation behavior.

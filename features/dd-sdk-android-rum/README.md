# Datadog RUM SDK for Android

See the dedicated [Datadog Android RUM Collection documentation][1] to learn how to send RUM data from your Android or Android TV application to Datadog.

[1]: https://docs.datadoghq.com/real_user_monitoring/android/?tab=kotlin

## Experimental model generation

Generate final experimental models for all ten RUM event schemas with:

```shell
./gradlew :features:dd-sdk-android-rum:generateNewRumModelsFromJson
```

The task writes Kotlin sources under
`build/generated/generateNewRumModelsFromJson/com/datadog/android/rum/model`,
including `NewViewEvent` and its nested types. These compile alongside the existing
legacy `ViewEvent` hierarchy.

Android variants consume the generation task directly. Normal builds run it when
needed; generated files are not committed:

```shell
./gradlew :features:dd-sdk-android-rum:compileDebugKotlin
```

The schema frontend and shared KotlinPoet backend live in the
[model generator included build](../../tools/model-codegen/README.md). RUM uses no
annotated model templates or model-generator KSP dependencies. Its existing KSP
setup remains for `noopfactory`. No Maven Local publication is required. See the
[schema task guide](../../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschemanew/README.md)
for options and schema behavior.

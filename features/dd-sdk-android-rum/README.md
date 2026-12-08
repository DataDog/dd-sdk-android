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

`view_update-schema.json` uses public constructors for `NewViewUpdateEvent` and
its nested models, with builder generation disabled. JSON serialization uses public
instance `toJson()` methods and public companion parsing methods with `@JvmStatic`
bridges. These delegate to each model's nested public `JsonAdapter` object.

Android variants consume the generation task directly. Normal builds run it when
needed; generated files are not committed:

```shell
./gradlew :features:dd-sdk-android-rum:compileDebugKotlin
```

The schema frontend and shared KotlinPoet backend live in the
[model generator included build](../../tools/model-codegen/README.md). Schema
generation runs directly through the Gradle task. RUM also uses the model-generator
KSP processor for the builder-only example below, alongside `noopfactory`.
No Maven Local publication is required. See the
[schema task guide](../../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschemanew/README.md)
for options and schema behavior.

## Experimental configuration builder

`SlowFramesConfiguration` uses `@ModelCodegen(builder = true, name = "NewSlowFramesConfiguration")`.
JSON generation stays disabled. After compiling RUM, inspect
`build/generated/ksp/debug/kotlin/com/datadog/android/rum/configuration/NewSlowFramesConfiguration.kt`.
The generated class has a private constructor and a nested `Builder` with five
setters and `build()`. No JSON methods are generated for it.

This example keeps the existing configuration class and SDK usages. Constructor
defaults and companion declarations are not copied by the processor, so all five
values must be supplied to the generated builder.

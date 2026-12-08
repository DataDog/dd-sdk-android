# JSON Schema model generation

This package provides the Gradle task for the
[shared model generator](../../../../../../../../../tools/model-codegen/README.md).
The schema frontend produces a shared model graph; the KotlinPoet backend emits
final models, builders and nested Gson tree adapters with public convenience
methods. It does not emit annotated Kotlin templates or run KSP.

## RUM experiment

Generate the ten experimental RUM event hierarchies with:

```sh
./gradlew :features:dd-sdk-android-rum:generateNewRumModelsFromJson
```

The task writes final Kotlin sources under
`features/dd-sdk-android-rum/build/generated/generateNewRumModelsFromJson`.
Roots use the `New` prefix, such as `NewViewEvent`, and retain their nested model
names. Android variants consume this generated source directory through the task
provider, so normal builds run generation when needed:

```sh
./gradlew :features:dd-sdk-android-rum:compileDebugKotlin
```

The old `src/main/modelTemplates` intermediate directory is no longer used.
Generated output belongs in `build/` and is not committed. Existing legacy RUM
models and their generation tasks remain in place.

RUM's schema models do not use KSP. Its separate `SlowFramesConfiguration` example
uses the builder-only KSP annotation, alongside `noopfactory`. The SDK includes the
generator through build-logic's settings for Gradle and IDE import.
Maven Local and a separate prototype checkout are not required.

The [Session Replay experiment](../../../../../../../../../features/dd-sdk-android-session-replay/README.md#generated-model-experiment)
uses the same generator for its three schema roots, with `New`-prefixed names.

## Registering another task

```kotlin
import com.datadog.gradle.plugin.jsonschemanew.GenerateJsonSchemaTask
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.schema.ModelCodegenConfig

val generateModels = tasks.register<GenerateJsonSchemaTask>("generateModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/events"))
    targetPackageName.set("com.datadog.android.events.model")
    destinationGenDirectory.set(layout.buildDirectory.dir("generated/generateModelsFromJson"))
    inputFiles.set(
        listOf(
            "event-schema.json" to ModelCodegenConfig(
                json = true,
                builder = true,
                name = "Event",
                constructorVisibility = ConstructorVisibility.PRIVATE
            )
        )
    )
}

androidComponents.onVariants { variant ->
    variant.sources.kotlin?.addGeneratedSourceDirectory(
        generateModels,
        GenerateJsonSchemaTask::destinationGenDirectory
    )
}
```

This is an example registration, not an additional task already present in RUM.
`inputFiles` is an explicit list of relative paths paired with `ModelCodegenConfig`.
Nested paths are allowed. Only listed files become roots; other files remain
available through `$ref`. Use each config's `name` to override the root name; an
empty name uses the schema title or filename. Both feature flags default to `false`
and constructor visibility defaults to `PRIVATE`, matching `@ModelCodegen`.

All files under `inputDir` and all per-file options participate in cache invalidation.
References must remain inside that directory; use a common ancestor when schemas
span multiple folders. Use a dedicated
`destinationGenDirectory`: successful generation replaces its entire contents;
failed parsing or emission leaves its previous contents intact. An empty root list
clears previously generated output.

Every selected schema emits a model. `builder` and `json` enable its builder and
public JSON methods independently, including nested models. With both disabled, generation
emits classes only; choose `INTERNAL` or `PUBLIC` constructors for direct construction.
JSON support code is generated automatically, including `org.json` conversion.
Generated JSON methods require Gson and `org.json` in the consuming compilation.
Each JSON-enabled model contains a public `JsonAdapter` object. Instance `toJson()`
and public companion parsing methods delegate to it. Adapter methods and companion
parsers have `@JvmStatic` bridges. Convenience readers share the companion with any
builder lambda factory; the nested adapter calls the model constructor directly.

## Schema behavior

Each root owns its referenced nested types, including cross-file references. The
reader resolves references and merges `allOf`. It retains the existing lowering
conventions: `anyOf` follows `oneOf`, and a union containing an array becomes its
first array alternative. This is not a full JSON Schema validator.

Inline objects, enums and unions are nested under the class containing their
property; inline array items follow the same rule. Explicit `$ref` targets share
declarations directly under the root, while union variants stay inside their sealed
class. For example, each Session Replay record has its own nested `Data` class.

Nullable builder properties default to null. All non-null, nonconstant properties,
including additional-properties maps, are required arguments in alphabetical order
for both builders and Kotlin factories. Pass empty maps explicitly when needed.
Constants and enum wire values come from schema metadata. Constructor default
expressions are not generated.

## Validation commands

Run from the SDK repository root:

```sh
./gradlew :model-codegen:core:test :model-codegen:json-schema:test
./gradlew :model-codegen:integration-tests:test :model-codegen:builder-only-tests:test :model-codegen:org-json-tests:test
./gradlew :features:dd-sdk-android-rum:testDebugUnitTest
```

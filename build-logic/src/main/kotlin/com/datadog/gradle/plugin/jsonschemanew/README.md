# JSON Schema model generation

This package provides the Gradle task for the
[shared model generator](../../../../../../../../../tools/model-codegen/README.md).
The schema frontend produces a shared model graph; the KotlinPoet backend emits
final models, builders and internal Gson tree adapters. It does not emit annotated
Kotlin templates or run KSP.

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
uses the builder-only KSP annotation, alongside `noopfactory`. The root settings include the generator
directly for IDE import; build-logic settings also include it for standalone use.
Maven Local and a separate prototype checkout are not required.

## Registering another task

```kotlin
import com.datadog.gradle.plugin.jsonschemanew.GenerateJsonSchemaTask

val generateModels = tasks.register<GenerateJsonSchemaTask>("generateModelsFromJson") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/events"))
    inputFiles.setFrom(inputDir.file("event-schema.json"))
    targetPackageName.set("com.datadog.android.events.model")
    destinationGenDirectory.set(layout.buildDirectory.dir("generated/generateModelsFromJson"))
}

androidComponents.onVariants { variant ->
    variant.sources.kotlin?.addGeneratedSourceDirectory(
        generateModels,
        GenerateJsonSchemaTask::destinationGenDirectory
    )
}
```

This is an example registration, not an additional task already present in RUM.
`inputFiles` defaults to JSON files below `inputDir`, but only immediate children
become roots. Select roots with `setFrom`, exclude helpers with `ignoredFiles`,
and rename roots with `inputNameMapping`.

All files under `inputDir` participate in cache invalidation. Set
`extraInputWatchDir` when references reach outside that directory. Use a dedicated
`destinationGenDirectory`: successful generation replaces its entire contents;
failed parsing or emission leaves its previous contents intact.

`generateBuilders` and `generateJsonAdapters` both default to `true`. Disabling
builders gives generated models internal constructors by default. Set
`supportsOrgJson` to `true` when the consumer provides `org.json`, as RUM does.
Generated JSON adapters require Gson on the consumer's compile/runtime classpath.

## Schema behavior

Each root owns its referenced nested types, including cross-file references. The
reader resolves references and merges `allOf`. It retains the existing lowering
conventions: `anyOf` follows `oneOf`, and a union containing an array becomes its
first array alternative. This is not a full JSON Schema validator.

Optional builder properties default to null, additional-property maps start empty,
and other non-null, nonconstant properties require setters. Constants and enum
wire values come from schema metadata. Constructor default expressions are not
generated.

## Validation commands

Run from the SDK repository root:

```sh
./gradlew :model-codegen:core:test :model-codegen:json-schema:test
./gradlew :model-codegen:integration-tests:test :model-codegen:builder-only-tests:test :model-codegen:org-json-tests:test
./gradlew :features:dd-sdk-android-rum:compileDebugKotlin
```

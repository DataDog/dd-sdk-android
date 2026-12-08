# Kotlin model generation

This included build generates Kotlin models, builders and Gson tree codecs from
JSON Schema or annotated Kotlin. Both frontends produce the same `ModelSpec` graph;
`KotlinModelGenerator` turns that graph into KotlinPoet `FileSpec` values. The shared
core has no KSP, Gradle or file-writing dependency.

## Modules

- `core`: shared model graph and KotlinPoet generators.
- `annotations`: source annotations in
  `com.datadog.android.model.codegen.annotations`.
- `json-schema`: schema reader and mapping into the shared graph.
- `ksp`: annotated Kotlin reader, KSP round handling and generated-file writing.

Three fixture modules compile generated sources and exercise their behavior:

- `integration-tests`: generated and existing models with JSON adapters, including
  nested models, enums, constants, additional properties and unions.
- `builder-only-tests`: builder generation without a Gson runtime dependency.
- `org-json-tests`: additional-property conversion for JSON containers and null sentinels.

The SDK includes this build through `build-logic/settings.gradle.kts` for Gradle
and IDE import. Sync the SDK project in Android Studio to load its subprojects.
Build logic also resolves the generator when opened separately.
Gradle substitutes the local modules for the
catalog dependencies; no Maven Local setup or external publication is required.

## JSON Schema input

The build-logic task reads schemas into the shared graph and writes final Kotlin
sources directly. There is no annotated Kotlin template between the schema reader
and the generator. See the [schema task guide](../../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschemanew/README.md)
for task options and the RUM experiment.

Each root has a `ModelCodegenConfig` with the same fields and defaults as
`@ModelCodegen`: `json`, `builder`, `name`, and `constructorVisibility`. Schema input
always generates a model, so disabling both features generates only the class.
An empty name uses the schema title or filename. Constructor visibility applies to
the root and its nested concrete models.

The schema reader resolves references and normalizes compositions directly on
parsed `JsonDefinition` values. It merges `allOf` requirements before choosing
Kotlin nullability. The mapper then allocates type names and produces `ModelSpec`
entries; there is no separate schema type hierarchy between these steps.

Separate schema declarations produce separate Kotlin types, even when their fields,
enum values, or union alternatives are identical. Explicit `$ref` uses share their
referenced declaration within each root. Inline objects, enums and unions are nested
inside the class containing their property, including inline array items. Referenced
types use a shared scope directly under the root; union variants stay inside their
sealed class. Numeric suffixes resolve name collisions only within the same enclosing
class, so separate records can each declare their own `Data` type.

Schema integers use `Long` by default; `"format": "int32"` selects `Int`.

The integration module includes [point-schema.json](integration-tests/src/main/json/point/point-schema.json),
matching the fields and documentation in its Kotlin point examples. Generate it with:

```sh
./gradlew :model-codegen:integration-tests:generatePointModels
```

The output is `integration-tests/build/generated/pointModels/kotlin/example/fixtures/schema/PublicPoint.kt`.
It uses a separate package so it can compile alongside the KSP-generated `example.fixtures.PublicPoint`.
Both expose `x: Int`, `y: Int?`, and `additionalProperties: MutableMap<String, Any?>`,
with a private constructor, builder, factory and JSON methods.

## Annotated Kotlin input

A consumer applying KSP can use the catalog entries:

```kotlin
dependencies {
    compileOnly(libs.modelGeneratorAnnotations)
    ksp(libs.modelGeneratorProcessor)
}
```

For example:

```kotlin
import com.datadog.android.model.codegen.annotations.ModelCodegen

@ModelCodegen(json = true, builder = true, name = "Point")
private class PointSpec(val x: Long)
```

This produces `Point`, its private constructor, `Point.Builder`, a nested
`Point.JsonAdapter`, and public convenience JSON methods. Annotated classes are
templates for new models; without an explicit `name`, the generated name appends
`Impl` to the source class name. `builder = true`
adds a nested builder, and `json = true` adds JSON methods independently. Both
options default to `false`; using the annotation without enabling either produces
a processor error. Annotated input classes remain part of the KSP consumer's
compilation.

`@ModelCodegen(json = true)` generates a new model with a nested JSON adapter and no
builder. It does not add serialization to the original handwritten class. Generated
adapters use Gson and include their conversion support code. Consumers provide Gson
and `org.json`; Android supplies `org.json` through the platform, and JVM fixtures
declare it as a dependency.

Generated models have private constructors by default. Set `constructorVisibility`
to `ConstructorVisibility.INTERNAL` or `ConstructorVisibility.PUBLIC` to allow direct
construction. Unannotated nested models inherit that setting. The nested JSON
adapter can invoke the generated private constructor.

For an existing class, use the separate `@JsonAdapter` annotation:

```kotlin
import com.datadog.android.model.codegen.annotations.JsonAdapter

@JsonAdapter
internal data class ExistingPoint(val x: Long)
```

Use `ExistingPointJsonAdapter.toJson(point)` to serialize and
`ExistingPointJsonAdapter.fromJson(jsonString)` to parse. This generates an
external adapter without another model or builder. The original
class and its referenced model types remain unchanged. Nested types receive
external adapters named with underscores, such as `Event_DetailsJsonAdapter` for
`Event.Details`. The adapter uses the existing constructor and property getters,
so these and their enclosing types must be accessible from the generated file;
private constructors and private classes require the generated-model approach.
External adapters follow the existing type's visibility, including `internal`.
A generated model can also reference a class annotated with `@JsonAdapter`: that
property keeps the existing type, and JSON conversion uses its external adapter.

Builders take all non-null, nonconstant constructor properties in alphabetical
order, including additional-properties maps. These arguments have no defaults;
pass the map explicitly, even when it is empty. Nullable properties start as
`null`. `build()` passes these values directly to the model constructor, without
`!!` or `checkNotNull`.

Kotlin callers can assign public builder properties or use a factory:

```kotlin
val point = Point(x = 42L) {
    x = 43L
}
```

The factory takes the same required arguments followed by a `Builder.() -> Unit`
lambda. It is an `operator fun invoke` on the model's companion, so nested models
support the same syntax, such as `Event.Payload(...) { ... }`. The factory and
property setters are `@JvmSynthetic`; Java callers use `new Point.Builder(42L)`
and the fluent `setX(...)` methods. Property getters remain available to Java.

The same annotation package also provides `JsonName`, `AdditionalProperties`,
`JsonConstant`, `JsonEnumValue` and `JsonValue`. These describe wire names, flattened
maps, fixed values, enum wire values and scalar/collection wrappers. Constructor
property KDoc is copied to builder properties and setters. Kotlin constructor default expressions
are not copied into generated models.

## Construction and output

Each `ModelSpec` describes either a generated model or an existing type with an
external adapter. `generateClass` selects this output; `generateBuilder` and `json`
control builders and JSON independently. IR constructors have no default arguments;
callers explicitly provide all options. The schema frontend takes constructor visibility
from each root's `ModelCodegenConfig`; KSP takes it from `@ModelCodegen`.

Generated models with JSON enabled contain a public `JsonAdapter` object with
`@JvmStatic` serialization and parsing methods. A public instance `toJson()` method
and public companion readers delegate to this adapter. JSON object models provide
`fromJson`, `fromJsonObject` and `fromJsonElement`; enums and unions provide `fromJson` and
`fromJsonElement`. JSON readers and the builder lambda factory share one companion.
For Kotlin `object` declarations, convenience readers live directly on the object.
Adapters construct models directly rather than going through builders. External
adapters provide the same operations on the existing type; KSP cannot add
convenience methods to that class.

Generated JSON adapters use explicit Gson tree conversion, including ordered
first-success union parsing. They do not use Gson reflection. Both frontends
preserve nested model names and pass wire metadata through the shared graph.
Readers use direct Gson access for required fields and safe access for optional
fields, without emitting Kotlin non-null assertions.

JSON generation includes an internal conversion helper for untyped values, including
additional properties. It always supports `org.json` objects, arrays, and null
sentinels. Helper names are scoped to a model root so independent generation runs
can coexist without a configurable runtime or helper name.

## Validation commands

Run from the SDK repository root:

```sh
./gradlew :model-codegen:core:test :model-codegen:json-schema:test
./gradlew :model-codegen:integration-tests:test :model-codegen:builder-only-tests:test :model-codegen:org-json-tests:test
./gradlew :features:dd-sdk-android-rum:testDebugUnitTest
```

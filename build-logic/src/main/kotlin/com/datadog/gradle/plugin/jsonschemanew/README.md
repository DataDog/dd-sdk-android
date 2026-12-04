# JSON Schema model templates

This package emits Kotlin source templates for the prototype KSP processor in
`~/projects/test-ksp`. It is independent of `jsonschema`; existing SDK generation
and module configuration continue using that package.

The schema reader resolves references, merges `allOf`, and lowers unions using the
existing generator's conventions. The emitter produces one self-contained private
`<Root>Spec` hierarchy per selected root, with:

- `@GenerateBuilder(name = "<Root>")` and `@GenerateJson` on the root.
- Direct property KDoc, Kotlin types/nullability, and `val`/`var` mutability.
- `@JsonName` for renamed fields and string enum values.
- `@AdditionalProperties` on flattened typed/untyped maps.
- `@JsonConstant` with primitive literal metadata and required/optional input policy.
- `@JsonEnumValue` for numeric/null enum values.
- Sealed unions with `@JsonValue` on primitive-wrapper properties.

Nested types keep their existing public names under the generated root. For example,
a private `ViewEventSpec` produces `ViewEvent`, `ViewEvent.Usr`, and so on. Templates
contain no JSON methods, builders, or runtime Gson dependencies of their own.

## Explicit regeneration

Import the new task type when manually migrating a module:

```kotlin
import com.datadog.gradle.plugin.jsonschemanew.GenerateJsonSchemaTask

tasks.register<GenerateJsonSchemaTask>("generateViewEventTemplate") {
    inputDir.set(layout.projectDirectory.dir("src/main/json/rum"))
    inputFiles.setFrom(inputDir.file("view-schema.json"))
    targetPackageName.set("com.datadog.android.rum.model")
    destinationGenDirectory.set(layout.projectDirectory.dir("src/main/modelTemplates"))
}
```

```sh
./gradlew :features:dd-sdk-android-rum:generateViewEventTemplate
```

The task above is an example to register during migration; it is not registered
by this change. It would write
`src/main/modelTemplates/com/datadog/android/rum/model/ViewEventSpec.kt`.
Commit the resulting templates. Add `src/main/modelTemplates` as a main Kotlin
source directory when enabling KSP for that module; normal compilation should
consume the committed sources without depending on the regeneration task.

`inputFiles` defaults to all JSON files under `inputDir`, but only its immediate
children become roots. Use `setFrom` to select individual roots or `ignoredFiles`
to exclude helper schemas. All files under `inputDir` are watched for cache
invalidation. For references outside it, set `extraInputWatchDir` as well.
`inputNameMapping` accepts the same filename-to-root-name mapping as the old task.

**Use a dedicated destination directory.** Successful regeneration replaces its
entire contents, removing stale templates. Failed parsing/emission leaves existing
outputs intact because files are generated in a staging directory first.

## KSP consumer setup

The emitted root name requires prototype version **0.3.1** or later:

```kotlin
dependencies {
    compileOnly("com.example.ksp:annotations:0.3.1")
    ksp("com.example.ksp:processor:0.3.1")
}
```

Apply the KSP plugin and make the locally published prototype artifacts available
through the consuming build's repository configuration. Generated JSON adapters
also need Gson on the module compile/runtime classpath. Neither dependency nor
repository configuration is added automatically by this package.

When migrating a root, stop generating its old public model before enabling the
new KSP output of the same name. The schema files and existing generator are not
changed by this package.

## Preserved scope

Each root owns its referenced nested types, including references originating in
other schema files; templates do not share inaccessible private roots. The reader
retains existing lowering behavior: `anyOf` follows `oneOf`, and a union containing
an array is reduced to its first array alternative. This is not a full JSON Schema
validator.

Constructor default expressions are not emitted. KSP builders currently use null
for optional fields, empty additional-property maps, and require other non-null
properties. Fixed values come from annotations, not initializer expressions.
Schema `internalModels` is not a new task option: these templates are private,
and the current builder prototype emits public models from private templates.

Private templates still compile into the library alongside KSP output; artifact
stripping is outside this generator.

## Validation

```sh
./gradlew :build-logic:test --tests 'com.datadog.gradle.plugin.jsonschemanew.*'
./gradlew :build-logic:test
```

Tests cover schema reference/merge behavior and template metadata, including
additional properties, constants, enums, primitive/object unions, property KDoc,
and independent private roots. The prototype KSP has separate compilation and
JSON round-trip tests.

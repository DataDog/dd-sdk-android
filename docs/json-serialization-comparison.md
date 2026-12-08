# Legacy and new JSON serialization

The original comparison was inspected on 2026-12-07. It compared legacy
`ViewUpdateEvent` with `NewViewEvent`, covering both writing and reading JSON.
`ViewUpdateEvent` was also
compared with `NewViewUpdateEvent` to separate generator changes from schema
differences.

**Implementation progress:** the numbered sections below preserve the original
comparison. Generated models now retain the legacy public instance serialization
and companion parsing entry points as convenience methods. These delegate to a
nested public `JsonAdapter`; its methods and companion parsers have `@JvmStatic`
bridges. Separately, `@JsonAdapter` generates an external adapter for an existing
class without generating another model. `@ModelCodegen` still generates models,
with independent `json` and `builder` options.

At that point, legacy JSON methods lived on the model and its companion. The new
implementation used ordinary generated `JsonAdapter` helpers, not Gson
`TypeAdapter`s, with no registration.

## 1. Serialization moves off the model

**Current status: legacy entry points preserved.** Generated models expose instance
`toJson()` and companion parsing methods that delegate to their nested
`JsonAdapter`. Convenience readers share the companion with any builder lambda
factory. Existing handwritten classes use external adapters through the separate
`@JsonAdapter` annotation.

Original finding:

Legacy code calls `event.toJson()` and delegates to `child.toJson()`. New code calls
`NewViewEvent.JsonAdapter.toJson(event)` and delegates to each child's adapter.
Each adapter is a singleton, rather than something constructed for every operation.

Sources: [legacy class generator][legacy-class], [new JSON generator][new-json].

## 2. The JSON API's visibility changes

**Current status: resolved.** Generated-model adapters and convenience JSON methods
are public. Adapter methods and companion parsers have `@JvmStatic` bridges.
External adapters follow the visibility of the existing type.

Original finding:

Legacy serialization methods and companion parsing methods are public; parsers
also have `@JvmStatic` bridges. New adapters are Kotlin `internal`, and their
functions have no `@JvmStatic` bridges. JSON operations therefore leave the
customer-facing Kotlin model API. Kotlin `internal` alone does not provide JVM
access control.

## 3. Nested model organization changes the delegation structure

Adapters now follow the model's actual nesting. Structurally identical
declarations are no longer merged. For example, legacy `ViewUpdateEvent` uses
`FeatureFlags` for both `featureFlags` and `context`; the new hierarchy has separate
`FeatureFlags` and `Context` types with their own adapters. Their JSON behavior can
still be identical.

## 4. Parsing entry points become more uniform

Legacy ordinary objects provide `fromJson(String)` and
`fromJsonObject(JsonObject)`. New adapters additionally provide
`fromJsonElement(JsonElement)`.

Parent adapters pass the JSON element directly to the child adapter. Legacy parent
code first extracts `.asJsonObject` itself. Consequently, malformed nested-object
errors can now identify the child type rather than the parent.

## 5. Deserialization still constructs models directly

The new parser does not go through the builder or lambda factory. Its nested
location lets it invoke a private model constructor directly. It uses named
constructor arguments where legacy parsing uses positional arguments. Constructor
defaults are not used as missing-field fallbacks in either implementation.

## 6. Primitive and constant writing is more explicit

Legacy code generally uses `json.addProperty(key, value)`; new code constructs
`JsonPrimitive(value)` and calls `json.add`. Ordinary output is equivalent.

Legacy constants serialize the model's fixed property, such as `type`. New code
emits the schema literal directly. Both validate constants when parsing, but new
failures name the field, for example `"Unexpected value for type"`.

New constant validation also constructs temporary expected JSON values, such as
`JsonPrimitive("view").asString`, where a direct Kotlin literal comparison would
suffice.

## 7. Enum serialization metadata moves into the adapter

Legacy enum instances store a private `jsonValue` property. New enums have no
stored JSON value; the adapter uses an exhaustive `when` mapping entries to
literals.

Parsing changes from `entries.first { ... }` to `when`. Unknown values still throw
`NoSuchElementException`, but new messages include the enum type and unknown value.

Sources: [legacy enum generator][legacy-enum], [new JSON generator][new-json].

## 8. Enum fromJson(String) changes meaning

Legacy enum parsing takes an already-decoded wire value, such as
`Source.fromJson("android")`. The new adapter parses JSON text first, so
`Source.JsonAdapter.fromJson("\"android\"")` decodes a JSON string literal.

Gson's permissive parser may also accept unquoted input; this is not a new
strict-JSON guarantee.

## 9. Collection conversion changes implementation

Legacy writers preallocate `JsonArray(list.size)`; new writers use `JsonArray()`
and generated loops. Similarly, legacy readers preallocate
`ArrayList(jsonArray.size())`, whereas new readers use `mapTo(ArrayList())`.

The new code therefore loses those capacity hints. This is a source-level
allocation difference, not a measured performance result.

## 10. Reserved additional-property names move into the adapter

Legacy code stores an internal `Array<String>` in the model companion. New code
stores a private `Set<String>` in the adapter.

The rule remains the same: additional properties cannot override declared wire
keys, even when a nullable declared field is omitted. New extras-only models also
check membership in an empty reserved-name set; legacy code skipped that check.

## 11. Arbitrary additional-property conversion becomes self-contained

Legacy code calls core's `JsonSerializer`. New code calls a generated helper,
currently named `NewActionEventJsonValues` because it is shared by the RUM
generation task's roots.

Most handling matches, including dates, recursive maps/iterables, existing Gson
trees, and stringification of unknown objects. There are two behavioral parity
differences if these values reach the converter directly:

- **`NULL_MAP_VALUE`:** legacy code converts the SDK sentinel to JSON null. New
  support lacks that case and would stringify the object.
- **`JSONObject.NULL`:** new support explicitly converts it to JSON null. Legacy
  code falls through to stringification, producing the JSON string `"null"`.

Sources: [core conversion][core-json], [generated conversion][new-support],
[SDK null sentinel][null-sentinel].

## 12. Some broader generator capabilities differ

These differences are not all exercised by the compared View hierarchies:

- New collection conversion recursively supports nested collections/maps; the
  legacy array writer rejects arrays of arrays.
- New constant generation also supports boolean/null constants.
- For unions elsewhere, legacy parsing tries every variant and then selects the
  first success. New parsing returns immediately on the first success. Priority
  stays the same, but later branches are no longer parsed.

Sources: [legacy class generator][legacy-class], [legacy union generator][legacy-union],
[new JSON generator][new-json].

## Schema differences

The exact two classes also have schema differences: `"type": "view_update"` versus
`"type": "view"`, and optional versus required view fields such as `time_spent`,
`action`, `error`, and `resource`. Their root key ordering differs too.

Those are not adapter changes. The same-schema
`ViewUpdateEvent`/`NewViewUpdateEvent` comparison preserves all 26 root keys and
their order.

Sources: [view schema][view-schema], [view-update schema][view-update-schema].

## Unchanged behavior

Both implementations manually build Gson trees, omit nullable declared fields,
retain untyped extras as raw Gson elements when reading, and construct JSON
without reflection or streaming. Neither generally treats an explicit JSON null
as a missing nullable property, performs full JSON Schema validation, deep-copies
supplied Gson trees, or adds per-value exception isolation.

[legacy-class]: ../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschema/generator/ClassGenerator.kt
[legacy-enum]: ../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschema/generator/EnumClassGenerator.kt
[legacy-union]: ../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschema/generator/MultiClassGenerator.kt
[new-json]: ../tools/model-codegen/core/src/main/kotlin/com/datadog/android/model/codegen/JsonCodecGenerator.kt
[new-support]: ../tools/model-codegen/core/src/main/kotlin/com/datadog/android/model/codegen/JsonSupportGenerator.kt
[core-json]: ../dd-sdk-android-core/src/main/kotlin/com/datadog/android/core/internal/utils/MiscUtils.kt
[null-sentinel]: ../dd-sdk-android-internal/src/main/java/com/datadog/android/internal/utils/MapUtils.kt
[view-schema]: ../features/dd-sdk-android-rum/src/main/json/rum/view-schema.json
[view-update-schema]: ../features/dd-sdk-android-rum/src/main/json/rum/view_update-schema.json

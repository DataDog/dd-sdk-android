# Rules-based configuration schema

`ufc.proto` is a copy of the Feature Flags backend schema for rules-based configuration.
The browser SDK keeps the same file in `openfeature-js-client` (`packages/core/proto/ufc.proto`), and the iOS SDK in
`DatadogFlags/Protos/ufc.proto`.

The Flags feature decodes it with the hand-written decoder in `com.datadog.android.flags.internal.rules`
(`UfcReader.kt` and the `Ufc*` types). There is no generated code and no protobuf dependency.

## When the schema changes

1. Copy the new `ufc.proto` here.
2. Update the matching `Ufc*` type: each message has a Kotlin type, and each field a tag constant
   (`field number shl FIELD_SHIFT or wire type`) and a branch in its `decode` function.
3. Add the new fields to `src/test/resources/rules/all-fields.txtpb`, encode it again with `protoc` (see the command
   in the file), and check the new fields in `RulesConfigurationDecoderTest`.

# Rules-based configuration schema

`ufc.proto` is a copy of the Feature Flags backend schema for rules-based configuration.
The browser SDK keeps the same file in `openfeature-js-client` (`packages/core/proto/ufc.proto`), and the iOS SDK in
`DatadogFlags/Protos/ufc.proto`.

The Flags feature decodes it with the hand-written decoder in `com.datadog.android.flags.internal.rules`
(`UfcReader.kt` and the `Ufc*` types). There is no generated code and no protobuf dependency.

## When the schema changes

1. Copy the new `ufc.proto` here.
2. Update the matching `Ufc*` type: each message has a Kotlin type, and each field a tag constant
   (`field number shl FIELD_SHIFT or wire type`) and a branch in its `decode` function. A message with a list has a
   `Builder` instead, with the branches in `merge` (see `UfcBuilder.kt`).
3. Add the new fields to `src/test/resources/rules/all-fields.txtpb`, encode it again with `protoc` (see the command
   in the file), and check the new fields in `RulesConfigurationDecoderTest`.
4. Build the schema for `RulesConfigurationDecoderProtobufJavaTest` again. This test compares the decoder with
   protobuf-java, which is a test dependency only. Run from `features/dd-sdk-android-flags`:

   ```sh
   protoc --proto_path=protos --include_imports \
     --descriptor_set_out=src/test/resources/rules/ufc-descriptor.binpb ufc.proto
   ```

## Decoding rules

The decoder follows proto3. It accepts and rejects the same bytes as the iOS decoder, which follows SwiftProtobuf:

- Unknown fields are skipped, so that a newer schema does not break an older SDK. A group (the wire types 3 and 4)
  is skipped like an unknown field, although proto3 has no groups.
- A known field with another wire type than its schema type is skipped like an unknown field, as in SwiftProtobuf and
  protobuf-java. The field keeps its default value.
- A singular message field that appears more than once is merged: later scalars win, repeated fields append, and
  message fields merge again. A oneof case merges with the same case and replaces another case. A map entry replaces
  the entry with the same key.
- Repeated number fields accept the packed and the unpacked encoding. Enums keep unknown values.
- The decoder rejects the whole configuration for truncated data, a varint longer than 10 bytes, a length past the
  end of its message, a field number outside 1 to 2^29 - 1, the wire types 6 and 7, an end-group tag without its
  start-group tag, a tag of more than 5 bytes in a message (in a map entry or a group, a tag can have up to 10 bytes),
  messages and groups nested more than 100 levels deep (the top-level message is the first level, and a map entry is
  not a level), and a string that is not valid UTF-8.

The shared decoding vectors of ffe-system-test-data (`ufc-protobuf-decoding/decoding-vectors.json`) list cases of
these rules, with the outcomes of SwiftProtobuf 1.41.0. The unit tests fetch them at the commit pinned in
`ci/feature-flags-precomputed-fixtures.json`, and `RulesConfigurationDecoderTest` checks that this decoder gives the
expected outcome of each one. The iOS SDK checks the same vectors. A change to these rules needs a change to the
vectors in ffe-system-test-data first, then in both SDKs.

protobuf-java is less strict in four cases: it keeps the low 32 bits of a tag or a length, it reads a tag of up to 10
bytes in a message, and it does not count the top-level message as a nesting level.
`RulesConfigurationDecoderProtobufJavaTest` checks these four rules on top of protobuf-java.

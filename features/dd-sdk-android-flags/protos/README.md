# Rules-based configuration schema

`ufc.proto` is a copy of the Feature Flags backend schema for rules-based configuration.
The browser SDK keeps the same file in `openfeature-js-client` (`packages/core/proto/ufc.proto`), and the iOS SDK in
`DatadogFlags/Protos/ufc.proto`.

The Flags feature decodes it with the hand-written decoder in `com.datadog.android.flags.internal.rules`
(`UfcReader.kt` and the `Ufc*` types). There is no generated code and no protobuf dependency.

## When the schema changes

1. Copy the new `ufc.proto` here.
2. Update the matching `Ufc*` type: each message has a Kotlin type, and each field a tag constant
   (`field number shl FIELD_SHIFT or wire type`) and a branch in its `decode` function. `LAST_FIELD` is the largest
   field number of the message.
3. Add the new fields to `src/test/resources/rules/all-fields.txtpb`, encode it again with `protoc` (see the command
   in the file), and check the new fields in `RulesConfigurationDecoderTest`.
4. Build the schema for `RulesConfigurationDecoderProtobufJavaTest` again. This test compares the decoder with
   protobuf-java, which is a test dependency only. Run from `features/dd-sdk-android-flags`:

   ```sh
   protoc --proto_path=protos --include_imports \
     --descriptor_set_out=src/test/resources/rules/ufc-descriptor.binpb ufc.proto
   ```

## Decoding rules

The decoder follows proto3, and it is strict, with the same rules as the iOS decoder, so that both SDKs accept and
reject the same bytes:

- Unknown fields are skipped, so that a newer schema does not break an older SDK.
- A singular message field that appears more than once is merged: later scalars win, repeated fields append, and
  message fields merge again. A oneof case merges with the same case and replaces another case. A map entry replaces
  the entry with the same key.
- Repeated number fields accept the packed and the unpacked encoding. Enums keep unknown values.
- The decoder rejects the whole configuration for truncated data, a varint longer than 10 bytes, a length past the
  end of its message, a field number outside 1 to 2^29 - 1, the wire types 3, 4, 6 and 7 (proto3 has no groups), a
  known field with another wire type than its schema type, and a string that is not valid UTF-8.

protobuf-java is less strict in four cases: it skips a known field with another wire type and an unknown group, and
it keeps the low 32 bits of a tag or a length. `RulesConfigurationDecoderProtobufJavaTest` checks these four rules on
top of protobuf-java.

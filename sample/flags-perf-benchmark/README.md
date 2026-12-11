# Flags performance benchmark (Android)

This standalone app measures the released `dd-sdk-android-flags` and
`dd-sdk-android-flags-openfeature` artifacts. It does not use the modules of this repository.
The SDK version comes from the `ddSdkVersion` Gradle property (default `3.17.0`).

## What it measures

Each process launch runs one benchmark and writes one JSON file.

- `startup` mode: `Datadog.initialize`, `Flags.enable` and `FlagsClient.Builder().build()` run on the main thread.
  The timer starts at `OpenFeatureAPI.setProviderAndWait(...)` (`init_call`) and stops when the call returns
  (`provider_ready_returned`). The app also records these marks, in ms from `init_call`:
  - `net_request_sent`, `net_response_first_byte`, `net_response_received`: OkHttp events of the precompute call.
  - `cache_write_start:<key>`: the SDK starts to persist the flags. Parsing and mapping are done at this time.
  - `cache_written:<key>`: the data store write is done.
  - `cache_read_done:<key>` and `first_flags`: a warm start reads the cached flags.
  - The edge cache response headers (`x-cache`, `age`, `x-served-by`, ...). Request headers are never recorded.
- `lookup` mode: after READY, it checks each flag result and then times each call alone with `System.nanoTime`.
  It times the OpenFeature client and the `FlagsClient` calls. A flag with a wrong or error result is not timed.

`TimingSdkCore` wraps the SDK core to add an OkHttp event listener and to time the Flags data store.
It does not change the requests or the stored data.

## Build

```bash
ANDROID_HOME=~/Library/Android/sdk ./gradlew -p sample/flags-perf-benchmark :app:assembleRelease
```

The release build is minified with R8 and signed with the debug key.

## Run

The inputs file holds the profiles and the client tokens. Keep it outside git.

```json
{
  "profiles": {
    "small": {
      "env": "bench-small",
      "clientToken": "<from STAGING.md>",
      "precomputeEndpoint": "https://preview.ff-cdn.datad0g.com/precompute-assignments",
      "probeFlag": {"key": "<flag>", "type": "boolean"},
      "typeFlags": [{"key": "<flag>", "type": "boolean|string|integer|double|object"}],
      "workflows": [{"name": "<name>", "key": "<flag>", "type": "string",
                     "context": {"targetingKey": "<key>", "attributes": {}},
                     "expectedVariant": "<variant>"}]
    }
  }
}
```

Timed runs take the shared Mac lock (`/tmp/ffe-perf-mac.lock`), cold boot the AVD with 4 cores and 4 GB,
and check that the Mac is on AC power, that no other simulator or emulator runs, and that the 1-minute load is below 6.0.

```bash
python3 sample/flags-perf-benchmark/scripts/flags_perf.py --inputs <inputs.json> --out <dir> --boot
```

Use `--no-lock` only for an untimed smoke test. Emulator numbers are not device numbers.

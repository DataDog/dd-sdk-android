#!/usr/bin/env python3

# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.

"""Run the NDK instrumentation suite on the API 37 ARM64 emulator."""

import sys

from run_instrumented_apks import (
    InstrumentationRun,
    emulator_for_api_level,
    parse_arguments,
    run_instrumented_apks,
)


def main() -> int:
    arguments = parse_arguments(__doc__)
    ndk_run = InstrumentationRun(
        label="ndk",
        test_apk_directory="features/dd-sdk-android-ndk/build/outputs/apk/androidTest/debug",
        instrumentation_package="com.datadog.android.ndk.test",
    )
    emulator = emulator_for_api_level(label="api-37", api_level=37, runs=(ndk_run,))
    return run_instrumented_apks((emulator,), dry_run_only=arguments.dry_run)


if __name__ == "__main__":
    sys.exit(main())

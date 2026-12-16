#!/usr/bin/env python3

# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.

"""Smoke-test LiteRT packaged into a release consumer app."""

import sys

from run_instrumented_apks import (
    InstrumentationRun,
    emulator_for_api_level,
    parse_arguments,
    run_instrumented_apks,
)


def main() -> int:
    arguments = parse_arguments(__doc__)
    apk_directory = "reliability/single-fit/session-replay-text-detection/build/outputs/apk"
    smoke_test = InstrumentationRun(
        label="session-replay-text-detection",
        app_apk_directory=f"{apk_directory}/release",
        test_apk_directory=f"{apk_directory}/androidTest/release",
        instrumentation_package="com.datadog.android.sessionreplay.textdetection.smoke.test",
    )
    return run_instrumented_apks(
        tuple(
            emulator_for_api_level(f"api-{api_level}", api_level, (smoke_test,))
            for api_level in (23, 24)
        ),
        dry_run_only=arguments.dry_run,
    )


if __name__ == "__main__":
    sys.exit(main())

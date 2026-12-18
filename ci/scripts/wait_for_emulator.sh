#!/usr/bin/env bash
#
# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.
#
# Waits until the emulator started by the KVM instrumentation jobs is ready for UI tests.
#
# Without this wait, the emulator cold boots while Gradle builds the test APKs, and the
# instrumentation can start within a minute of boot. On API 23, a crash or ANR dialog
# raised during that boot can hold window focus for minutes, and every Espresso
# interaction fails with RootViewWithoutFocusException until it goes away.

set -euo pipefail

BOOT_TIMEOUT_SECONDS=300
# API 23 dismisses crash dialogs after five minutes.
FOCUS_TIMEOUT_SECONDS=330
STABLE_FOCUS_CHECKS=3

focused_window() {
  adb shell dumpsys window windows 2>/dev/null | tr -d '\r' | grep -m 1 'mCurrentFocus' | sed 's/^ *//' || true
}

echo "Waiting up to ${BOOT_TIMEOUT_SECONDS}s for the emulator to boot"
boot_deadline=$((SECONDS + BOOT_TIMEOUT_SECONDS))
until [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == "1" ]]; do
  if ((SECONDS >= boot_deadline)); then
    echo "The emulator did not boot within ${BOOT_TIMEOUT_SECONDS}s"
    adb devices -l || true
    exit 1
  fi
  sleep 2
done
echo "The emulator booted after ${SECONDS}s"

# Crash and ANR dialogs have the window titles "Application Error: <process>" and
# "Application Not Responding: <process>".
focus_deadline=$((SECONDS + FOCUS_TIMEOUT_SECONDS))
stable_checks=0
last_focus="not checked"
while ((stable_checks < STABLE_FOCUS_CHECKS)); do
  if ((SECONDS >= focus_deadline)); then
    echo "Window focus did not settle within ${FOCUS_TIMEOUT_SECONDS}s: ${last_focus:-unknown}"
    exit 0
  fi
  sleep 5
  focus="$(focused_window)"
  if [[ "$focus" != "$last_focus" ]]; then
    echo "Focused window: ${focus:-unknown}"
    last_focus="$focus"
  fi
  if [[ "$focus" == *"Application Error"* || "$focus" == *"Application Not Responding"* ]]; then
    stable_checks=0
    # Some API levels close error dialogs on this broadcast; API 23 waits for the dialog to time out.
    adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1 || true
  elif [[ "$focus" == "mCurrentFocus=null" ]]; then
    stable_checks=0
  else
    stable_checks=$((stable_checks + 1))
  fi
done
echo "The emulator is ready after ${SECONDS}s"

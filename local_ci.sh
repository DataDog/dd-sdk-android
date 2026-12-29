#!/usr/bin/env bash

local_ci_usage="Usage: local_ci.sh [-n|--clean] [-a|--analysis] [-c|--compile] [-t|--test] [-h|--help]"

CLEANUP=0
ANALYSIS=0
COMPILE=0
TEST=0

export CI=true

while [[ $# -gt 0 ]]; do
  case $1 in
  -n | --clean)
    CLEANUP=1
    shift
    ;;
  -a | --analysis)
    ANALYSIS=1
    shift
    ;;
  -c | --compile)
    COMPILE=1
    shift
    ;;
  -t | --test)
    TEST=1
    shift
    ;;
  -h | --help)
    echo "$local_ci_usage"
    shift
    ;;
  *)
    echo "unknown arg: $1"
    echo "$local_ci_usage"
    exit 1
    ;;
  esac
done

# exit on errors
set -e

if [[ $CLEANUP == 1 ]]; then
  echo "-- CLEANUP"

  echo "---- Clean repository"
  ./gradlew clean
  ./gradlew --stop
fi

if [[ $ANALYSIS == 1 ]]; then
  echo "-- STATIC ANALYSIS"

  echo "---- KtLint"
  ./gradlew ktlintCheckAll

  echo "---- Detekt"
  ./gradlew detekt --continue

  if [[ $COMPILE == 1 ]]; then
    echo "------ Detekt test pyramid rules"
    ./gradlew checkTestPyramidCoverage
  else
    echo "------ Detekt Custom Rules & API Coverage ignored, run again with --analysis --compile"
  fi

  echo "---- AndroidLint"
  ./gradlew :lintCheckAll --continue

  echo "---- 3rd Party License"
  CURRENT_BRANCH=$(git rev-parse --abbrev-ref HEAD)
  if [ "$CURRENT_BRANCH" = "develop" ]; then
    DEPS_CHANGED=$(git diff --name-only HEAD -- 'gradle/libs.versions.toml' '**/build.gradle.kts' || true)
  else
    DEPS_CHANGED=$(git diff --name-only develop... -- 'gradle/libs.versions.toml' '**/build.gradle.kts' || true)
  fi
  if [ -n "$DEPS_CHANGED" ]; then
    ./gradlew checkDependencyLicenses
  else
    echo "  No dependency changes"
  fi
fi

if [[ $COMPILE == 1 ]]; then
  echo "-- COMPILATION"

  echo "---- Assemble Libraries, Unit Tests & Instrumentation APKs"
  ./gradlew assembleLibrariesDebug assembleDebugUnitTest :instrumented:integration:assembleDebugAndroidTest
fi

if [[ $TEST == 1 ]]; then
  echo "---- Unit tests (Debug & Release)"
  ./gradlew uTD uTR
fi

unset CI
echo "-- Done ✔︎"

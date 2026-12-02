# Shared rules-based evaluation cases

These files are copied unchanged from [DataDog/ffe-system-test-data](https://github.com/DataDog/ffe-system-test-data/tree/fe24ed2c4872bf109b0c71ffb2229152d76b8963), pinned to commit `fe24ed2c4872bf109b0c71ffb2229152d76b8963`, the commit that the browser SDK pins:

- `evaluation-cases/*.json`: the cases of the `core` suite.
- `rules-resources/generated/canonical-evaluator/ufc.pb`: the protobuf that the production converter generated from the suite's `ufc-config.json`.
- `rules-resources/generated/manifest.json`: the flags that the converter omitted.
- `ufc-config.json`: the configuration that `ufc.pb` comes from. `ufc.pb` has no randomization activations at this commit, so the experimentation opt-out cases also run on this file, which `UfcJsonEncoder` converts for the flags that `ufc.pb` has.
- `evaluation-suites/dependent-flags/`: the `dependent-flags` suite. It has no generated protobuf, so `UfcJsonEncoder` converts its `ufc-config.json` in the test.
- `evaluation-suites/regex/`: the `regex` suite, without `cases/backtracking.json`. Its inputs are made to be slow in a backtracking engine such as `java.util.regex`. `UfcJsonEncoder` also converts this suite's `ufc-config.json`.

`RulesSystemTestDataTest`, `RulesDependentFlagsSystemTestDataTest` and `RulesRegexSystemTestDataTest` run them against `RulesEvaluator`. To update them, copy the same paths from a new commit and update the commit above.

Source license: Apache License 2.0, as in this repository.

Datadog ffe-system-test-data
Copyright 2026-Present Datadog, Inc.

This product includes software developed at Datadog (https://www.datadoghq.com/).

# Documentation map

Use this map to find SDK guidance and repository validation procedures.
Contributors start with the contributor guide, then read the relevant module
instructions and run the affected module's validation tasks from the agent guide.
SDK users start with the root README and the guide for their product or integration.

| Reader need | Authoritative route |
| --- | --- |
| SDK capabilities and customer documentation | [SDK overview](../README.md) |
| Developer setup and contribution process | [Contributor guide](../CONTRIBUTING.md) |
| Module ownership, code conventions, and validation commands | [Agent guide](../AGENTS.md) |
| Custom static analysis rules | [Detekt rules](../tools/detekt/README.md) |
| Kotlin models, builders and JSON codecs | [Shared model generator](../tools/model-codegen/README.md) |
| JSON Schema generation tasks | [Schema task guide](../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschemanew/README.md) |
| Suppressed public data classes and visibility recommendations | [Public data-class assessment](public-data-class-audit.md) |
| SDK initialization and multiple instances | [Core SDK guide](../dd-sdk-android-core/README.md) |
| RUM setup | [RUM guide](../features/dd-sdk-android-rum/README.md) |
| Log collection | [Logs guide](../features/dd-sdk-android-logs/README.md) |
| Application examples | [Sample guide](../sample/README.md) |
| Compilation and runtime problems | [Advanced troubleshooting](advanced_troubleshooting.md) |
| Measured SDK overhead and measurement conditions | [Performance evidence](sdk_performance.md) |

Product and integration READMEs remain authoritative for their modules.
Performance measurements describe the recorded revisions and devices, not all SDK versions.
Use device-dependent validation only when a connected device or emulator is available.
The agent guide distinguishes those tasks from unit tests and static analysis.

## SDK agent skills

Use the [agent guide](../AGENTS.md) to select the skill for the current task.
These links point to the tracked skill sources. The `.agents/skills/` and
`.claude/skills/` directory aliases expose the same files to agent hosts.
Link to the canonical `ai/skills/` paths, not to the aliases. Alias presence alone
does not prove that an agent host loads a skill.
Edit the source once rather than creating separate copies for each host.

| Task | Skill and expected outcome |
| --- | --- |
| Write or revise Kotlin tests and fixtures | [sdk-tests](../ai/skills/sdk-tests/SKILL.md): apply the repository's test conventions. |
| Review a branch or PR | [sdk-review](../ai/skills/sdk-review/SKILL.md): assess defects and report actionable findings. |
| Write commits or PR titles | [sdk-commit](../ai/skills/sdk-commit/SKILL.md): use ticket-based titles and concise commit bodies. |
| Prepare SDK changes for a PR | [sdk-pr-prepare](../ai/skills/sdk-pr-prepare/SKILL.md): run the selected build, lint, test, and generated-file workflow. |
| Create or update a Graphite PR stack | [sdk-pr-stack](../ai/skills/sdk-pr-stack/SKILL.md): follow the selected stack workflow and its prerequisites. |

Load only the skills relevant to the task and follow their own decision points.
Stack operations apply only when a stack is requested. Device-dependent tasks
require the device or emulator described by the selected procedure.

## Documentation ownership and review

Assess documentation impact from changed behavior and reader needs. Include necessary
documentation for changed behavior or procedures in the implementation PR.
Code-only or test-only fixes with no reader impact can require no documentation
change. Record the reason and keep correct explanations unchanged.
Revise a README or map only for a concrete reader need or navigation gap.
Review affected documentation for factual accuracy, navigation, reader purpose,
and the scope of any instructions. Preserve useful existing guidance.
Use short sentences and active voice. A mechanical result does not establish
semantic accuracy or full Simplified Technical English compliance.
Record actual validation results in task output or reports. Include these details
in PR descriptions only when relevant to review, following the
[PR preparation skill](../ai/skills/sdk-pr-prepare/SKILL.md).
Leave unrelated legacy prose for a separate change. Do not require diagrams,
design documents, or a prose review exercise for an internal code or test fix.
Literate conventions apply only after explicit adoption.

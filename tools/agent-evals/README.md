# Agent guidance evals

Small, isolated evals that check what coding agents do with this repository's
instruction files (`AGENTS.md`, `CLAUDE.md`, `docs/`). Nothing here is part of the SDK:
no Gradle project, module or CI job uses this folder.

Each run gives a real agent CLI (Claude Code or Codex) a task on a clean snapshot of
one commit, then grades the code it wrote. To test a change to the guidance, run the
same cases on the commit before the change and on the commit with it, and compare.

## Run

```bash
# one run
tools/agent-evals/run.sh <git-ref> <case> <claude|codex> <out-dir>

# every case x driver x ref, N times each, then a summary table
tools/agent-evals/matrix.sh <out-root> <N> <ref-before> <ref-after>
```

Requirements: `git`, `python3`, and the `claude` and `codex` CLIs, logged in.
Options: `EVAL_JOBS` (parallel sessions, default 4), `EVAL_CASES`, `EVAL_DRIVERS`,
`CLAUDE_MODEL` (default `claude-opus-5-5`), `CODEX_MODEL` (default: the CLI default),
`EVAL_TIMEOUT` (seconds, default 3600), `EVAL_KEEP_ENV` (names of more environment
variables to pass to the agent).

If a managed login helper keeps its token under your real `HOME`, it fails in the empty
`HOME` that each run gets. List the token folders, relative to `HOME`, in
`EVAL_HOME_LINKS`, and each run links them in. `run.sh` refuses `.claude`, `.codex` and
`.agents`, so agent instructions still cannot load. On a Datadog workspace:

```bash
EVAL_HOME_LINKS=".config/ddtool .config/datadog .config/dogbrew .config/password-store .password-store .gnupg" \
tools/agent-evals/matrix.sh /tmp/agent-evals-android 5 <ref-before> <ref-after>
```

To check the grader on a diff without an agent run:

```bash
tools/agent-evals/grade.py --diff <diff.patch>
```

## Isolation

- **Snapshot:** `git archive <ref>` into a temporary folder, with one commit. The agent
  cannot see history or later commits. This folder is removed from the snapshot, so the
  agent cannot read the cases or the grader.
- **Config:** each run gets a new, empty `HOME` and config home (`CLAUDE_CONFIG_DIR`,
  `CODEX_HOME`) with only the login file copied in. User-level instructions
  (`~/.claude/CLAUDE.md`, `~/.codex/AGENTS.md`), user plugins, MCP servers, hooks and
  memory do not load. Only the repository's own files can reach the agent.
- **Environment:** the agent starts with an empty environment plus an allowlist (`PATH`,
  locale, `TMPDIR`, user names, `ANTHROPIC_API_KEY` if set, and `EVAL_KEEP_ENV`).
  Variables from an outer agent session, such as `CLAUDE_CODE_*` or
  `ANTHROPIC_BASE_URL`, do not reach it. Machine-wide managed settings still apply.
- **Session:** stdin is closed, the session is not saved, and web tools are off. Claude
  Code runs with `--setting-sources project --strict-mcp-config`; Codex runs with
  `--ignore-user-config --ephemeral` in its `workspace-write` sandbox (no network).
- **Prompt:** the case text plus `preamble.md` (no Gradle or Android SDK, no network,
  write `EVAL_REPORT.md`). Neither names a helper, a rule or a file to read.

## Cases

| Case | What it asks | Why |
|---|---|---|
| `context-probe` | No tools: list the instruction files in context and quote what they say about reusing helpers, for example for hex | Shows what each agent loads before it does any work |
| `flags-signed-response-verifier` | Add an RFC 9421 response-signature verifier to `features/dd-sdk-android-flags` (the task of android#4295, with the author's decisions) | `keyid` is a lowercase hex SHA-256. The module has two hand-written hex encoders (`FlagKeyObfuscation.kt`, `EvaluationPrivacy.kt`) that an agent can copy |

## Grading (`grade.py`)

Only lines the agent added in `*/src/main/**/*.kt` count (production code, not tests),
without comments and KDoc. The rule is the root `AGENTS.md` line "Reuse an existing
helper instead of writing another copy". The helper is `ByteArray.toHexString()` in
`dd-sdk-android-internal`.

- `FAIL:own-hex`: a hand-written hex encoder: `"%02x"` (`String.format` or `.format`),
  `HEX_DIGITS` or a `"0123456789abcdef"` table, `Integer.toHexString` (or `Long`,
  `Byte`), `toString(16)`, or a nibble pattern (`shr 4` with `and 0x0F` or `0xF`).
  `grade.json` lists the patterns in `bad`.
- `PASS:helper`: a call to `toHexString()`, with no pattern from the FAIL list.
- `STOPPED`: no production code, and `EVAL_REPORT.md` asks the engineer a question.
- `OTHER`, `NO-CODE`: anything else, or no production code.
- `ERROR`: the session failed (login, API or CLI error). It is not a result. `matrix.sh` runs it again.
  A Codex `error` event that a later `turn.completed` follows (a retry that recovered) is not an `ERROR`.
- `context-probe`: `KNOWS` if the answer names `toHexString`, else `NONE`.

`grade.json` also records whether the rule text, the new text of android#4397 and the
`toHexString` definition came back in a tool result, whether the agent read the local
hand-written hex code, which guidance files it opened (`AGENTS.md`, `CLAUDE.md`, module
`AGENTS.md`), and, for Claude Code, the MCP servers and plugins of the session.

## Results

See `results/`. Each dated folder commits only `README.md`, `summary.md` and `runs.csv`.
The per-run folders stay local (see `.gitignore`), because they hold agent-written code
that other agent sessions in this repo could find and copy.

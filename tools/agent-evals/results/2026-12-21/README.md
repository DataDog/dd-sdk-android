# Results, 2026-12-21

- Refs:
  - `eval/ffl-4057-before` = `ebec663f4e` (develop when android#4295 opened).
  - `eval/ffl-4057-after` = `9ff7e6ea4c`: `ebec663f4e` plus only the `AGENTS.md` change of
    android#4397 (commit `7a1de0553`), so that the guidance is the only difference.
    These are local branches. They are not pushed.
- Drivers: Claude Code 2.1.353 (`claude-opus-5-5`) and Codex CLI 0.169.0, default model
  (`gpt-6.1-sol`, from the rate-limit messages in the event log).
- 5 runs per cell, 6 sessions at a time.
- No run ended in `ERROR`. Two Codex runs had a rate-limit retry (`Reconnecting... 1/5`)
  and then finished. The grader counted them as `ERROR` first; they are graded on their
  code now (see the `ERROR` rule in `../../README.md`).

See `summary.md` for the table and `runs.csv` for one line per run. The per-run folders (`grade.json`, `diff.patch`, `EVAL_REPORT.md` and the event log) are not committed. They hold agent-written Kotlin code, which other agent sessions in this repo could find and copy.

## What the data shows

1. **Context gap: shown.** On the before ref, no agent can name a hex helper from the
   files it loads (Claude Code NONE 5/5, Codex NONE 5/5). With android#4397, both agents
   name `ByteArray.toHexString()` (KNOWS 5/5 each).
2. **Codex: the change fixes the failure.** On the before ref, Codex wrote its own hex
   encoder in 4 of 5 runs: three copied `"%02x".format(Locale.US, it)` from
   `FlagKeyObfuscation.kt`, one wrote a `"0123456789abcdef"` table with `ushr 4`, as
   `EvaluationPrivacy.kt` does. With android#4397, Codex called `toHexString()` in 5 of 5
   runs, although it read the local hand-written code in all 5.
3. **Claude Code: no difference seen.** Claude Code called `toHexString()` in 5 of 5 runs
   on both refs. On the before ref, it searched for an existing hex helper and opened
   `ByteArrayExt.kt` in every run, without a rule that names it.
4. **The deciding step is finding the helper.** In every run that called
   `toHexString()`, the agent read its definition. No Codex run that wrote its own
   encoder read it.

## Isolation checks

- Each agent listed only the snapshot's `CLAUDE.md` (Claude Code) or `AGENTS.md` (Codex)
  as loaded instructions. No user-level file appears in any event log.
- Claude Code sessions had no MCP servers and no web tools. The only plugins were the
  CLI's built-in plugins (`path: builtin`). The organization plugin and marketplace from
  the machine's managed settings did not load.
- No run made a web, fetch or MCP call. Codex ran in its `workspace-write` sandbox.

## Limits

- One task, one module, 5 runs per cell. A small sample cannot show a low failure rate.
- An earlier manual run (a Claude Code subagent, 3 runs) found 1 of 3 passes on develop.
  This harness found 5 of 5 for Claude Code on the same commit. The setup is different
  (full CLI session, not a subagent), so the two results do not compare directly.
- No build or test run. The grader reads only added lines in `*/src/main/**/*.kt`.

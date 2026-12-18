---
name: sdk-pr-stack
description: >-
  Create or update GitHub stacked PRs for dd-sdk-android with the gh-stack
  extension (`gh stack`). Use when splitting a feature branch into stacked PRs,
  rebasing a stack after committed changes, or pushing updates to an existing
  stack. Accepts create or update.
when_to_use: >-
  Creating stacked PRs, splitting commits into reviewable PRs, running autostack,
  propagating changes through a stack tracked by gh-stack, rebasing a stack onto trunk, or
  proposing a split for a change above the PR size budget.
argument-hint: "create | update"
---

# sdk-pr-stack — GitHub stacked PRs with gh-stack

## Choose the action

Read the action from the invocation arguments (`$ARGUMENTS` in Claude Code) or an
unambiguous user request. The supported actions are:

| Action | Invocation | Workflow |
| --- | --- | --- |
| `create` | `/sdk-pr-stack create` | [references/create.md](references/create.md): split the current feature branch into stacked PRs, using existing commits or an approved auto-rebase plan. |
| `update` | `/sdk-pr-stack update` | [references/update.md](references/update.md): rebase the existing stack and push its updated branches. |

Load the selected workflow in full and follow only that workflow.

- If the action is missing or the request is ambiguous, ask the user to choose
  `create` or `update` before starting either workflow.
- If an explicit action is unsupported or both actions are supplied, show
  `/sdk-pr-stack create` and `/sdk-pr-stack update` as valid usage and stop.
- Do not choose `create` merely because `update` cannot find an existing stack.

## Shared rules

- Follow the repository's `AGENTS.md` for ticket IDs, branch names, commit
  headers, and PR templates. The default PR base in this repository is `develop`.
- Stacks are managed with the [gh-stack](https://github.com/github/gh-stack)
  extension of the GitHub CLI. Never use Graphite (`gt`).
- In `create` mode, load the sibling [sdk-commit](../sdk-commit/SKILL.md) before
  generating commit messages or PR titles. Pass those rules to any analysis subagent.
- In `update` mode, preserve file contents and commit messages. Do not commit,
  amend, split commits, or run the create workflow. Resolving rebase conflicts is
  the only exception, and only after the user approves it.
- Preserve unrelated working-tree changes and the source branch. Stage only the
  files the user approved; never run `git add -A`.
- Keep approval choices from the selected workflow: create supports a local dry
  run, and update supports rebase-only. Honor choices already made in this session.
- Never run `gh stack unstack` without `--local`: without it, the command also
  deletes the stack on GitHub.
- When file exclusions are requested in `create` mode, use auto-rebase mode;
  whole-commit cherry-picks in direct mode would reintroduce excluded files.
  Build exclusion pathspecs as a shell array of `:(exclude)<pattern>` entries
  and pass it as `"${EXCLUDE_PATHSPECS[@]}"`.

## PR size budget

A PR should contain at most **500 changed lines of production code**
(additions + deletions). `AGENTS.md`, `sdk-pr-prepare`, and the `create` split
all use this budget and the count below.

Count only the PR's own changes, against its parent:

- If `gh stack view --json` lists the current branch under `branches`, `$PARENT`
  is the branch listed just before it, or the reported `trunk` for the first
  branch. Counting from the trunk would include every PR below it.
- Otherwise, `$PARENT` is the PR base branch (`develop` unless the user named
  another).

Production code means Kotlin, Java, and C/C++ sources plus Gradle build scripts.
Tests (`src/test*`, `src/androidTest*`, `tools/unit`, `reliability/`,
`instrumented/`), `sample/`, generated `api/*` files, `transitiveDependencies`,
`LICENSE-3rdparty.csv`, documentation, detekt YAML, and JSON schemas do not count.

```bash
MERGE_BASE=$(git merge-base "$PARENT" HEAD)
git diff --numstat "$MERGE_BASE" HEAD -- \
  ':(glob)**/*.kt' ':(glob)**/*.java' ':(glob)**/*.c' ':(glob)**/*.cpp' ':(glob)**/*.h' \
  ':(glob)**/*.gradle.kts' ':(glob)**/*.gradle' \
  ':(exclude,glob)**/src/test*/**' ':(exclude,glob)**/src/androidTest*/**' \
  ':(exclude)tools/unit' ':(exclude)reliability' ':(exclude)instrumented' ':(exclude)sample' \
  | awk '$1 != "-" { lines += $1 + $2 } END { print lines + 0 }'
```

When the count exceeds 500 and the change has a clean split that keeps each PR
compilable and its tests with its code, propose splitting it into a stack. Do not
propose a split when no clean split exists. Do not split, rewrite commits, or
create branches until the user explicitly approves. When proposing, show the
count and the usage hint below, translated into the session language.

### Usage hint

> This change has <N> changed lines of production code, above the 500-line PR
> budget (tests, `sample/`, generated `api/*` files, `transitiveDependencies`,
> `LICENSE-3rdparty.csv`, docs, detekt YAML, and JSON schemas do not count). I suggest
> splitting it into stacked PRs and will start only after you approve.
>
> **Using `/sdk-pr-stack`:**
> - `/sdk-pr-stack create` splits the current branch into stacked PRs, either
>   from the existing commits or by re-slicing the diff (auto-rebase). A local
>   dry run is available before any PR is created on GitHub.
> - `/sdk-pr-stack update` propagates changes made on any branch of the stack:
>   it rebases the branches above and pushes them (`gh stack rebase` and
>   `gh stack push`), or rebases locally only.
>
> **Useful gh-stack commands:**
> - `gh stack view` — show the stack.
> - `gh stack up` / `down` / `top` / `bottom` — move between stack branches.
> - `gh stack add <branch>` — add a branch on top of the stack.
> - `gh stack merge` — merge a PR together with all PRs below it.

## Agent compatibility

The workflow references retain the source agent's tool names. Use the equivalent
tools available in the current agent:

- `AskUserQuestion`: the host's user-input tool; if unavailable, ask in chat
  and wait for the answer before any dependent action.
- `Skill`: invoke the named skill, or read its linked `SKILL.md` in full.
- `Read`, `Glob`, `Write`: use filesystem tools and the host's file-editing
  tool. Preserve multiline PR descriptions in files and pass them with `--body-file`.
- `Agent`: use the host's subagent tool for the analysis step. If unavailable,
  perform the analysis in the main agent and preserve the same review checkpoints.

# sdk-pr-stack update — Rebase and Push a gh-stack PR Stack

Follow the shared rules in [../SKILL.md](../SKILL.md), then execute this workflow. Do not run the create workflow or rebuild the stack from scratch.

Conduct the entire session in the language the user used when invoking the skill.

The user has made changes to the current branch (or one of its ancestors in the stack) and needs those changes propagated through all descendant branches and pushed to remote so every PR in the stack reflects the latest state.

---

## Step 0 — Pre-flight checks

### 0.1 Git repository

```bash
git rev-parse --is-inside-work-tree 2>/dev/null
```

If this fails, abort: "This directory is not a git repository."

### 0.2 `gh` and gh-stack are installed and authenticated

```bash
command -v gh && gh auth status && gh extension list | grep -q 'github/gh-stack'
```

If `gh` is not found, abort: "GitHub CLI (`gh`) is not installed. Install it (https://cli.github.com) and retry."

If `gh auth status` reports no logged-in account, tell the user to run `! gh auth login` (an interactive login in this session) and reply once done. Never ask the user to paste a token into the chat: it would end up in the model context and the session transcript. If the user pastes a token anyway, do not echo or use it, and recommend revoking it. After the user confirms, re-run the check. If still failing, abort.

If the gh-stack extension is missing, use `AskUserQuestion`:

- **Install gh-stack (Recommended)** — run `gh extension install github/gh-stack` and continue.
- **Abort** — exit.

### 0.3 Current branch is not protected

```bash
git rev-parse --abbrev-ref HEAD
```

Save the result as `$BRANCH`. If it is `main`, `master`, or `develop`, abort: "You are on a protected branch (`$BRANCH`). Update operates on feature branches only. Switch to a branch in your stack and retry."

### 0.4 Verify the branch is tracked by gh-stack

```bash
gh stack view --json
```

The branch is **tracked** when the command succeeds and lists `$BRANCH` under `branches`. Save the reported `trunk` as `$TRUNK` and the branch names in order as the stack.

If the command fails with `is not part of a stack`, abort: "`$BRANCH` is not tracked by gh-stack. Switch to a branch of your stack, or use `/sdk-pr-stack create` to build one." Do not adopt or migrate stacks created by other tools.

If the stack has only `$BRANCH`, it is a single-branch stack. Use `AskUserQuestion`:

- **It's a single-branch stack — update anyway** — proceed; the rebase still updates the branch onto the trunk and pushes it.
- **Abort — I may be on the wrong branch** — exit; the user can switch to the correct branch and re-invoke the skill.

---

## Step 1 — Show the current stack

Display the full stack to the user:

```bash
gh stack view --short
```

Check the other worktrees before touching the working tree:

```bash
git worktree list --porcelain
```

- **Stack branch in another worktree.** Git cannot rebase a branch checked out in another worktree. If any stack branch other than `$BRANCH` appears in a `branch refs/heads/<name>` line, list each such branch with its `worktree` path and abort:

  > "These stack branches are checked out in other worktrees and cannot be rebased: <list>. Switch those worktrees to another branch (or update from them), then re-run `/sdk-pr-stack update`."

- **Trunk in another worktree.** If `$TRUNK` is checked out in another worktree, `gh stack rebase` cannot fast-forward it. It prints `Failed to fast-forward`, rebases the stack onto the stale local trunk, and reports success. The other worktree stays untouched. Warn the user and use `AskUserQuestion`:
  - **Continue** — the stack is rebased onto the local `$TRUNK`, not onto the latest remote `$TRUNK`.
  - **Abort** — exit; the user can update `$TRUNK` in its worktree and retry.

Then show uncommitted changes on the current branch:

```bash
git status --porcelain
```

If there are uncommitted changes, warn the user:

> "There are uncommitted changes on `$BRANCH`. Update works on committed history. Please commit or stash your changes before updating."

Then use `AskUserQuestion`:

- **Stash changes and continue** — run `git stash push -u -m "stack-update-<timestamp>"`, record the created stash's SHA from `git stash list --format='%H %gs'`, and proceed. Suggest restoring it with `git stash apply <sha>` at the end.
- **Abort** — exit the skill.

---

## Step 2 — Choose the update mode

Use `AskUserQuestion`:

- **Rebase and push the full stack (Recommended)** — run `gh stack rebase`, then `gh stack push`.
- **Rebase only (no push)** — run `gh stack rebase`; the user pushes later with `gh stack push`.
- **Abort** — exit.

Save the chosen mode as `$MODE`.

Do not use `gh stack sync` for this workflow. In gh-stack v0.0.2 it does not rebase descendants after a commit is added to a branch in the middle of the stack: it pushes them stale and still prints `Stack synced`.

---

## Step 3 — Update the stack

### 3.1 Rebase

```bash
gh stack rebase
```

`gh stack rebase` fetches the remote, fast-forwards `$TRUNK` when it can, and rebases every branch onto its parent, bottom to top.

- If the output contains `Failed to fast-forward`, tell the user explicitly that the stack was rebased onto the local `$TRUNK`, not onto the latest remote `$TRUNK`.
- If it stops on a conflict, go to 3.3.
- Any other failure: surface the output verbatim and stop. Do not retry automatically.

### 3.2 Verify and push

Run `gh stack view --json` and check that no branch reports `"needsRebase": true`. If one does, surface the output and stop: do not push a partially rebased stack.

In rebase-only mode, stop here and go to 3.4. Otherwise push:

```bash
gh stack push
```

`gh stack push` pushes all stack branches atomically with `--force-with-lease`. If it fails (auth, network, branch protection, a lease rejected because the remote branch moved), surface the output verbatim and stop. Do not retry automatically or force-push by other means.

### 3.3 Conflicts

Show the conflicting branch and files from the output, then use `AskUserQuestion`:

- **Help me resolve the conflicts (Recommended)** — proceed with the steps below.
- **I'll resolve them myself** — tell the user to resolve the conflicts, `git add` the files, and run `gh stack rebase --continue` (or `gh stack rebase --abort` to restore all branches), then re-run `/sdk-pr-stack update`. Exit.

When helping:

1. For each conflicting file, show both sides and propose a resolution that preserves the intent of both changes. Apply it only after the user approves that file; if the intent is unclear, ask instead of guessing.
2. `git add` the resolved files, then run `gh stack rebase --continue`. Repeat for further conflicts.
3. If the user wants to stop at any point, run `gh stack rebase --abort` and exit.
4. After the rebase completes, continue with 3.2.

### 3.4 Show the result

```bash
gh stack view --short
```

---

## Step 4 — Wrap up

Tell the user:

- The final stack state (`gh stack view --short` output).
- PR URLs of the stack branches (`gh pr view <branch> --json url -q .url`), or a note that nothing was pushed in rebase-only mode and that `gh stack push` publishes the branches.
- Whether the stack was rebased onto the latest remote `$TRUNK` (see 3.1).
- If a stash was created in Step 1, remind them: "Your changes are stashed — run `git stash apply <sha>` to restore them, then drop the entry."

End the session.

---

## Key principles

- Never commit, amend, or change file content, except resolving rebase conflicts after the user approves each resolution.
- Never force-push directly; rely on `gh stack push`, which pushes with `--force-with-lease`.
- Never resolve conflicts without explicit approval.
- Surface `gh` errors verbatim — do not attempt silent recovery or workarounds.
- Do not trust a success line alone: check for `Failed to fast-forward` and for branches that still need a rebase.
- An update of a single-branch stack is valid; do not block it.

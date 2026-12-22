# Conflict repair in the review step: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Execution: native, in this session.

**Goal:** a conflicting factory pull request repairs itself in the review step; every other wait names the conflict.

**Architecture:** `ChecksReader`'s forge read also returns the conflict. `ChecksWaitResolver` stores it on
`review_checks_wait`. The item sweep reads the stored answer and offers the item to `WorkReviewCheckRepairs`, which
starts a batch that merges the base through the land fix's path.

**Spec:** docs/superpowers/specs/2026-12-22-review-conflict-repair-design.md

## Global constraints

- No build, test or lint on this host: CI verifies. Each test is written with its code and read in CI.
- An unknown mergeable answer starts nothing and changes nothing stored.
- Every forge read is made before the locks; every fact is read again under them.
- `REVIEW_FIX_HANDOFF_REASONS` in Java and TypeScript stay equal (`workReasons.test.ts`).

## Review focus

- GitHub's `baseRefOid` and REST `base.sha` are stale (measured on artyomsv/code-spire#648): use the branch's tip.
- A head with no checks at all starts its review after 60 s: a conflict just found holds it until the next read.
- The old head's wait must not start a paid review while its repair runs.
- Checks that are green on a conflicting head: no repair, the review starts, land repairs.
- A repair whose push conflicts again: the earlier batch is closed, and a new one starts for the new head.

## Tasks

1. **Read** (`spire-scm-github`): `GitHubRollupChecks` asks `mergeable baseRef { target { oid } }`; `LandState.mergeable`
   and `mergeableState="dirty"`; the REST fallback reads the branch tip of a dirty pull request. Tests:
   conflicting, mergeable, unknown, tip preferred, REST tip.
2. **Verdict and wait** (`review/checks`): `MergeState(boolean conflicts, String baseBranch, String baseTip)`,
   `ChecksVerdict.merge()` (null while unknown) and `.conflicting()` (false while unknown); V158
   `review_checks_wait.conflicting`; `ChecksConflicts.record(Run, MergeState, Instant askedAt)` and `.holdsStart(Run)`,
   which holds a start once per round; `ConflictRepairHold.unlessRepairing` refuses the start of a head under repair.
   Tests: resolver, store, hold.
3. **Batch** (`work`, `spire-contract`): kind `conflict`, `base_branch`/`base_tip` on `work_review_fix`, state
   `conflicted`, four `review_fix_conflict_*` reasons, prompt, `current()` with the base tip. Tests: prompt, one batch per
   head, both problems in one batch, limit, failed run, permit with the base tip.
4. **Trigger** (`WorkReviewStatusReader`, `WorkReviewCheckRepairs`): reason `review_waits_on_conflict`; Review `approve`
   shows it and starts nothing. Tests: both modes, unknown answer, manual `/fix`.
5. **Screen** (`spire-ui`, read model): `waitsOnConflict` on the list row and the detail; reasons; rounds. Tests: words.
6. **Docs**: `changelog.d/fixed-issue-664.md`, CONTRACT, UNVERIFIED, CLAUDE.md status line.

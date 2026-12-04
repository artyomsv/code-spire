# Review quality 6a: CI checks and code scanning alerts as review inputs

> Executed natively (superpowers:executing-plans). Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §4.
> Part of #391. Increment 6 is split in three pull requests: 6a (this: CI state and scanning alerts), 6b (thread
> replies from people with push access), 6c (the harness wall clock scales with the change).

**Goal:** a review (API and harness) sees the head commit's CI checks, a short log tail of up to three failed GitHub
Actions jobs, and the open code scanning alerts on the changed files. A read the credential may not make is one note
in the posted summary.

**Architecture:** the same route as the rule files (4a). The review worker reads at diff-fetch, where the SCM
credential is; the items ride `DiffFetched.ciContext` → `GatherContext.ciContext` → `ContextRequest.ciContext`; a
credential-free `CiContextProvider` contributes them. The prompt puts them first in `{{context}}` (API) and in their own
section of `/inputs/context.md` (harness). `INPUT_NOT_READ` items never reach the model: they become
`ReviewResult.inputNotes`, listed under "Inputs not read" in the summary.

## Global constraints

- No local builds; CI proves it. Mutation-check every guard.
- Every new wire component is nullable-compatible; every wither carries every component (CLAUDE.md gotcha).
- All new inputs are fenced untrusted data with hard caps. A fork PR gets check names and conclusions only.
- A failed or refused read never fails the review.

## Tasks

1. **Contract.** `scm/CheckRun(name, conclusion, logRef)`, `scm/ScanningAlert(tool, rule, severity, path, line,
   message)`; `DiffSource.fetchCheckRuns`, `fetchCheckLogTail`, `fetchScanningAlerts` (defaults: empty / null);
   `ContextItem.CI_CHECKS`, `CI_LOG`, `SCANNING_ALERT`, `INPUT_NOT_READ`, `ciKind`; `ciContext` on `DiffFetched`,
   `GatherContext`, `ContextRequest` with `withCiContext`, carried by every wither; `ReviewResult.inputNotes` with
   `withInputNotes`, carried by every wither. Snapshot golden updated.
2. **GitHub.** `GitHubClient.getTail(path, maxBytes)`: a bounded streaming GET that follows the host-pinned
   redirects and keeps the last `maxBytes`. `GitHubCiReads`: check runs (latest, 3 pages of 100) plus commit
   statuses; an Actions check run's id is its `logRef`; job logs; open alerts on `refs/pull/N/merge` (404 → none).
   Tests against a local HTTP server, as the other GitHub adapter tests.
3. **Worker.** `RepoCiInputs.read(...)` builds the items and notes (caps: 60 checks, 3 logs of 80 lines / 6,000
   chars, 30 alerts of 600 chars; ANSI and timestamps stripped); `DiffWorker` calls it; `RetryingDiffSource`
   wraps the three reads; `CiContextProvider` (FirstLevelOnly) added beside the rules provider; `ContextWorker`
   carries `ciContext`; `ReviewClipping` and `HarnessRules` put the notes on the result; `PartialReviewNote` lists
   them.
4. **Orchestrator.** `ResultSaga` carries `ciContext` from `DiffFetched` to `GatherContext`.
5. **Prompt.** `ReviewPromptBuilder` renders the CI items first in `{{context}}` and drops `INPUT_NOT_READ`;
   `Built.inputNotes`; harness `context.md` gets a "CI checks and code scanning alerts" section; the tests lens
   names a failed check and an alert; the harness preamble names them; `tools/review-eval/prompt.txt` follows.
6. **Docs.** UNVERIFIED (not live-proven; the token permissions), REPO-RULES or SECURITY (fencing and fork rule),
   upgrade note naming `checks: read`, `actions: read`, `security_events: read`.

## Worked if (spec increment 6, half)

Findings that cite a failing check appear where CI was red (measured on a replay or a live PR after merge).

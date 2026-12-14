# Big pull request diffs on GitHub: short design

Date: 2026-12-14. Size: a small change.

## Intent

The review of `stukans/monorepo#1997` (305 changed files, a rename) failed. GitHub refuses the one-call
diff (`Accept: application/vnd.github.diff` on the pull request) above 300 files. Every review, API or
harness, starts with that call in `DiffWorker.fetchDiff`, so the review fails before the model or the
agent starts. A pull request above 300 files must get a review, and one above the operator's limit must
get a named refusal, not a failure.

## Goals

- A GitHub pull request above 300 files is reviewed, up to the configured file limit.
- The file limit has a default of 500 and the operator changes it in Settings → General.
- Above the limit the review is refused `diff_too_large` (the existing refusal), on every forge.

## Non-goals

- No clone in the review worker.
- No change to how GitLab or Bitbucket read a diff.
- No change to `DiffBudget`: it still cuts the diff to the model window and names the omitted files.

## Anti-goals

- A pull request of 300 files or fewer must read exactly as it does today (same call, same bytes).
- A file that GitHub returns without a patch must never look reviewed.

## Approaches

1. **Paged file list (chosen).** On GitHub's refusal, read `GET /pulls/{n}/files?per_page=100` page by
   page (GitHub serves at most 3,000 files) and build the same `Diff`. One adapter changes.
2. **Clone in the worker.** Works at any size, but the review worker has no git and no workspace today.
   Too large for this defect.
3. **Refuse above 300 files.** Cheap, but the pull request that started this gets no review.

The operator chose 1, with pages of 100 files and a default limit of 500 in the app settings.

For the limit, two ways were considered: reuse the existing "Max changed files" cap
(`caps.max-changed-files`) with a default of 500, or add a second field for the paged read only. The
operator chose to reuse the existing field: one number, one place.

## Design

### GitHub adapter (`spire-scm-github`)

- `GitHubDiffSource.fetchDiff` keeps the one-call diff first. When GitHub refuses it for size (HTTP 406;
  the builder confirms the exact status and body against GitHub's documentation and pins it in a
  WireMock test), it reads the paged file list.
- Each entry gives `filename`, `previous_filename`, `status`, `changes` and `patch`. As built: paths and the
  kind of change come from those fields, and only the `patch` goes through `UnifiedDiffParser`, under a
  fixed header, so no path needs a quoting rule.
- An entry with no `patch` becomes a file with no hunks. As built: when its `changes` count is above zero
  the file is `tooLarge` and the `Diff` is `truncated`, which already stops an approval. With `changes` 0
  (a pure rename, a binary file) it is neither; without this rule a rename of 305 files could never be
  approved.
- As built: paging is by `page` number, stops after a short page, and reads at most 30 pages (3,000
  files). A pull request whose `changed_files` is above 3,000 fails as too large before any page.
- `fetchCompareDiff` (the re-review's "change since last time") has the same limit and no usable paged
  form. As built: nothing changes there. The refusal throws as before, and both callers
  (`ReconcileSteps.compareOrNull`, `InterHeadDiff.fetch`) already fall back to the whole pull request
  diff on any exception.
- The refusal is not transient: `RetryingDiffSource` must not retry it.

### The limit (`spire-orchestrator`, `spire-ui`)

- `CapPolicy.maxChangedFiles()` returns 500 when the setting is unset or not a positive number. Its
  class comment ("unset means unlimited") is rewritten for this one key, with the reason.
- The existing gate in `ResultSaga.diffSizeDecision` refuses above the limit with `diff_too_large`.
  Nothing new there.
- Settings → General, "Max changed files": the hint says the default is 500, the placeholder is `500`.
  As built: the screen reads the stored value (`CapPolicy.storedMaxChangedFiles`), so an unset limit
  stays a blank field.
  The field takes 1 to 3,000 (the server rejects more; GitHub cannot serve more).
- The worker reads all pages before the orchestrator decides. A refused pull request costs at most 30
  GitHub calls. This is my call: passing the limit to the worker changes a wire record, and the gate
  already exists on the orchestrator.

### Behaviour change on upgrade

A deployment with the field empty had no limit. After the upgrade it has 500, on every forge. GitLab and
Bitbucket reviews above 500 files are refused until the operator raises the number. This goes in
docs/HISTORY.md under Upgrading.

## Tests

- Adapter, against WireMock: a refused diff reads three pages and gives 305 files; a rename, an added
  file, a deleted file and a file with no patch each parse correctly; 300 files or fewer makes no
  `/files` call; the compare refusal gives the fallback.
- `CapPolicyTest`: unset gives 500; a stored value wins; zero and text give 500.
- `DiffSizeGateTest`: 500 passes and 501 is refused with nothing stored.
- UI: the hint, the placeholder and the 3,000 bound.
- Each new guard is mutation-checked before the last review round.

## Docs

CLAUDE.md status (rewrite, not append), docs/HISTORY.md (the milestone and Upgrading), docs/UNVERIFIED.md
(the paged read is proven against WireMock only until `stukans/monorepo#1997` is re-run live),
docs/SCM-MAPPING.md (the GitHub diff limits).

## Success check

CI is green on the pull request, and a Re-run of `stukans/monorepo#1997` on `spired.dev` after the
release posts a review.

## Left to the builder

- The exact HTTP status and body GitHub sends for the refusal.
- How a no-patch file is written so `UnifiedDiffParser` keeps it as a file with no hunks.
- Whether the `Link` header parsing reuses `GitHubCiReads`' paging.

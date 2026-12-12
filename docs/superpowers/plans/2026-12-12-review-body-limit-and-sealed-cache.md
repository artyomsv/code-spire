# Review body limit and the sealed idempotency cache

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Items 1 and 2 of artyomsv/code-spire#529: a comment body never exceeds its forge's limit, and the review
worker's idempotency cache stores no finding text in plain text.

**Architecture:** (1) One pure clipper in `spire-contract`, called by every body-sending method of each forge
adapter with that forge's limit. (2) One worker helper seals each JSON payload written to
`comment_idempotency.posted_ref` with the worker's existing `EncryptionService`, reads legacy plain JSON, and a
startup backfill seals the rows already stored.

**Spec:** the issue (items 1 and 2), `docs/SECURITY.md` (findings encrypted at rest), ADR-014.

## Global Constraints

- No local builds or tests; CI verifies. Java: 4-space indent, explicit types, no `var`.
- `spire-contract` stays framework-free (`PureModulesAreFrameworkFreeTest`).
- Findings at rest are Tink-encrypted, AAD mandatory. AAD for a cache row: `reviewId|commit|anchorKey`, as
  `AgentReviewWorker.aad` already uses.
- The `FAILED|` prefix stays in the clear (`CommentIdempotencyStore` matches `LIKE 'FAILED|%'`).
- A clipped body keeps its whole first line: `findReview` matches the run marker on line 1 by `startsWith`.

## Review Focus

1. A body cut inside a fenced code block: the note must not land inside the fence.
2. A cut between the two halves of a surrogate pair (an emoji in model text).
3. A legacy plain-JSON row read after the upgrade: it must still re-emit, not fail the redelivery.
4. Two workers backfilling the same row: the update is conditional on the old value, so one wins and the other skips.
5. A row whose value is a forge ref, a review mark, a label outcome or `FAILED|…`: never touched by the backfill.

## Rulings after the plan review (2026-12-12)

These replace the task text they contradict.

1. **Backfill by key, not by content** (C1): `anchor_key IN ('LLM', 'LLM:reconcile') OR anchor_key LIKE 'LLM@%'
   OR anchor_key LIKE 'harness:prepare#%' OR anchor_key LIKE 'harness:finish#%' OR anchor_key LIKE
   'harness:declined#%'`, and the value starts with `{` or `[`. Harness rule notes and agent lines are free text
   and are never touched.
2. **Only rows older than one day** (C2): `posted_at < now() - interval '1 day'`, past any ack age, so a row an
   in-flight round or an older worker in a rolling deploy may still read is left alone. The backfill runs off the
   start path as a `@Scheduled(every = "6h", delayed = "2m", concurrentExecution = SKIP)` job, in batches of 500, at
   most 20 batches a run; rows age into it.
3. **A sealed row that cannot be opened throws** (I1) `IllegalStateException` with no cause (non-retryable, as
   `HarnessReviewWorker.readPreparedPrior` does), never null: a null or empty outcome would spend a paid call again.
   `open(null)` stays null.
4. **The summary is bounded first** (I2): `ReviewWorker.renderSummary` clips the model's own summary to 20,000
   UTF-8 bytes with the same clipper, so the finding lists after it survive; the adapter clip is the backstop.
5. **Fences are tracked, not counted** (I3): an opener is 0 to 3 spaces then 3 or more backticks or tildes; its
   closer is the same character, at least as long, with nothing else on the line. A cut inside a fence moves back to
   before the opener when that keeps line 1; otherwise the clipper closes with the opener's own run.
6. **Limits are UTF-8 bytes** (I4): bytes are never fewer than characters, so the GitHub limit holds under any
   reading. GitHub 65,000, GitLab 999,000, Bitbucket Cloud 32,000.
7. **A clip is logged** (M4): each adapter logs a WARN with the forge, the pull request and the bytes left out.
8. **Rollback** (C2): a worker older than this one cannot read a sealed row; its redelivery of a sealed round fails.
   HISTORY says so. Roll every review worker together.
9. **Out of scope, recorded in UNVERIFIED** (M5): `GitHubPullRequestSink` (factory PR bodies) and tracker comments
   are not clipped.

---

### Task 1: `ForgeBodyLimit` in `spire-contract`

**Files:** Create `spire-contract/src/main/java/dev/codespire/contract/port/ForgeBodyLimit.java`, its test.

**Produces:** `static String clip(String body, int limit)`; constants `GITHUB = 65_000`, `GITLAB = 999_000`,
`BITBUCKET_CLOUD = 32_000`.

- Unchanged when `body` is null or `body.length() <= limit`.
- Otherwise keep a prefix that, with the note, fits in `limit`: cut at the last newline in the last 2,000 characters
  of the room if there is one; never inside the first line unless the first line alone is over the room; never
  between a high and a low surrogate. If the kept text has an odd number of lines starting with three backticks, add
  a closing fence line. Then the note: `\n\n> **Note:** this comment was cut to fit the forge's size limit; N
  characters were left out.` (N = `body.length()` minus the kept length).
- Limits: GitHub's is 65,536 by every error report (none official; characters or bytes is unclear), so 65,000;
  GitLab documents 1,000,000; Bitbucket Cloud documents none, and Bitbucket Server's 32 KB is the nearest measured
  figure, so 32,000. The last two go into `docs/UNVERIFIED.md`.

**Tests (`ForgeBodyLimitTest`):** under and at the limit unchanged; a long body ends at or under the limit with the
note and the right N; the first line kept whole; a cut inside a fence gets a closing fence before the note; a cut that
would split a surrogate pair moves back one char; a first line longer than the room is cut too (nothing else fits).

### Task 2: Every adapter clips

**Files:** `GitHubCommentSink`, `GitHubReviewApi`, `GitLabCommentSink`, `BitbucketCloudCommentSink`, their tests.

- Every method that sends a body passes it through `ForgeBodyLimit.clip` with its forge's limit: summary, inline,
  reply (all paths), update comment, and on GitHub the review body, each inline comment body inside a review, the
  updated review body and the dismissal message.
- Tests (WireMock, as each test class already does): GitHub `postReview` and `postSummary` with a 70,000-char body
  send at most 65,000 and keep line 1; GitLab and Bitbucket `postSummary` with a body over their limit send at most
  it. One test per adapter shows a short body is sent unchanged.

### Task 3: `SealedPayload` and the five writers

**Files:** Create `spire-review-worker/.../pipeline/SealedPayload.java`, its test. Modify `ReviewWorker`
(`writeResult`/`readResult`), `ReconcileCall` (`writeOutcome`/`readOutcome`), `HarnessReviewWorker` (`write`,
`writeEvent`, `readPreparedPrior`, `readGenerated`), `HarnessScope` (`rememberDeclined`, `bound`), with
`DeclinedMatch.write`/`read` left as JSON only.

**Produces:** `SealedPayload(EncryptionService)`; `String seal(String reviewId, String commit, String key, String
json)`; `String open(String reviewId, String commit, String key, String stored)` returning the JSON, or the stored
text unchanged when it starts with `{` or `[` (a legacy plain row: base64 never does), or null when null or it cannot
be opened (logged). AAD = `AgentReviewWorker.aad(reviewId, commit, key)`.

- Each writer seals what it already writes; each reader opens before parsing and keeps its existing null or
  exception behaviour for an unreadable payload.
- Tests: round trip; legacy `{…}` and `[…]` pass through; another row's AAD gives null; null gives null. In the
  existing re-emit tests (`ReviewWorkerTest`, `HarnessReviewWorkerFinishTest`, the reconcile replay test) the stored
  value is no longer plain JSON (assert it does not start with `{`) and the re-emit still works; one test per reader
  seeds a legacy plain row and re-emits from it.

### Task 4: Backfill the stored rows

**Files:** Create `spire-review-worker/.../pipeline/SealedPayloadBackfill.java` (a `@Startup` bean), its test-database
test.

- On start, in batches of 500: `SELECT review_id, commit, anchor_key, posted_ref FROM comment_idempotency WHERE
  posted_ref LIKE '{%' OR posted_ref LIKE '[%'`, seal each, `UPDATE … SET posted_ref = ? WHERE review_id = ? AND
  commit = ? AND anchor_key = ? AND posted_ref = ?` (the old value: a concurrent worker's update wins). Stops when a
  batch seals nothing. A failure is logged and stops the backfill, never the start; legacy rows still read.
- Tests (test database): a plain JSON row is sealed and opens to the same JSON; a forge ref, a review mark, a
  `FAILED|` row and an already sealed row are untouched; a row changed between select and update is skipped.

### Task 5: Docs

`docs/SECURITY.md` (the plain-text sentence about the stored review result), `docs/DATA-MODEL.md` (the
`comment_idempotency` entry: `posted_ref`, what is sealed), `docs/UNVERIFIED.md` (the forge limits not measured
live; the issue's items 1 and 2 entries updated), `docs/HISTORY.md` (one entry; upgrading: no migration, the
backfill runs at the worker's start, roll back keeps working only for rows written before the upgrade).

Then the PR (`Part of artyomsv/code-spire#529`), CI, mole, live test on the dev stack.

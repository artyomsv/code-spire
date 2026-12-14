# The review waits for the required checks only

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** On GitHub, a review that waits for CI ("Start review: After checks finish") waits only for the checks the
target branch requires, when it requires any. A check nobody requires (on 2026-12-12, GitHub's own "Semgrep OSS"
code-scanning run stayed `queued` for hours) no longer holds the review until the 60-minute timeout, which never
approves.

**Architecture:** The GitHub lander already reads the pull request (with its base branch) and every check of the head.
It now also reads the base branch's required checks and reports a second summary over them, `LandState.required`. The
review wait's `ChecksVerdict` uses that summary when it is present, the whole one otherwise. The land path keeps the
whole summary: it already defers PENDING to GitHub's `mergeable_state` and deliberately fixes a failed check that is not
required. The webhooks are unchanged: the last required check's `check_suite` or `status` event wakes the wait as
today, the 5-minute sweep still backs it, and a stuck check that sends no event is simply not counted.

**Spec:** `docs/superpowers/specs/2026-11-24-review-waits-for-ci-design.md` ("Required versus optional checks: every
check counts", line 72, is amended), ADR-047 (amended 2026-11-24).

## Global Constraints

- No local builds or tests; CI verifies. Java 4-space indent, explicit types.
- Provider neutrality (`CoreIsProviderNeutralTest`): the contract and the orchestrator name no forge; "required" is a
  domain word, the rulesets and protection reads stay in `spire-scm-github`.
- No file over 300 lines grows (`.codespire` size rule); move new work into new classes.

## The reads (GitHub)

1. **Rulesets:** `GET /repos/{o}/{r}/rules/branches/{base}` (needs Metadata: read, which every token has). Each rule of
   `type: required_status_checks` lists `parameters.required_status_checks[]` with `context` and an optional
   `integration_id`.
2. **Classic branch protection, read-only:** `GET /repos/{o}/{r}/branches/{base}` carries
   `protection.required_status_checks.contexts` and `.checks[] {context, app_id}`. Whether a read-only token sees them
   is **not verified**; the dedicated protection endpoint needs Administration: read, which the bot lacks. The live test
   settles it; if the field is absent, classic protection is not covered and UNVERIFIED says so.
3. The required set is the union of both. A 404 or a non-rate-limit 403 on either read counts as "none from that
   source" (as `workflowsOf` treats a lasting refusal); a rate limit or a 5xx fails the check read, which is read again
   (today's rule for every other read).

## Matching and counting

- A check run counts when its `name` equals a required `context` and, when the requirement names an app
  (`integration_id` / `app_id`), its `app.id` equals it. A commit status counts when its `context` equals a required
  `context` with no app, or any app (statuses carry no app id).
- A required context with no run and no status yet is PENDING (GitHub shows it as "Expected").
- `SupersededCancellations` and the incomplete-history rule apply before the filter, as today.
- `LandState.required` is null when nothing is required (the wait counts every check, as today).

## Review Focus

1. A branch that requires a check the head never reports (wrong name): the review waits to the 60-minute timeout, as
   GitHub blocks the merge too. The wait is logged as pending until it times out.
2. Required checks all green, an optional one red: the review starts and may approve (the land fix still sees the red
   one). The review body says nothing new; the land path is unchanged.
3. A rulesets read refused or missing (older GitHub Enterprise without rulesets): today's behaviour.
4. Two required checks with the same name from two apps: matched by app id.
5. A matrix job (`build (ubuntu)`, `build (windows)`) required by its full name: exact name match, as GitHub does.

## Redesign after the code review of PR artyomsv/code-spire#544 (2026-12-13, the operator's choice)

The review found the rules copy wrong in several ways GitHub handles itself: a requirement pinned to an app, two apps
requiring one name, required workflows, a status evaluated on the test merge commit, an unreadable protection read as
none, and branch names with a slash. **Replaced:** the wait asks GitHub, in one GraphQL query
(`GitHubRollupChecks`, the port method `readForReview(repo, pullRequest, head)`), for the pull request's state, its target
branch and the head's status rollup, page by page, with `isRequired(pullRequestNumber:)` on each check. It counts the
required checks when there are any and every check of the same answer otherwise, so a retarget can never join two reads,
and the query reads no annotations (the REST read after a refusal still does). The rollup lists the same runs as the REST read (compared on five commits on
2026-12-14, one with a re-run job), replaced cancelled runs included, so those are dropped here too; a run whose id or
app GitHub did not name replaces nothing. Anything missing from an answer fails the read: a gap is never "no checks" or
"not required". Only a refusal (no permission, or a server that does not know the field) falls back to every check by
the REST read; GitHub answers GraphQL faults with HTTP 200 too, so the error types decide, and the bell names the type
instead of asking for a permission the token has. The reviewer wrapper is `ReadOnlyLander`, tested through
`ChecksReader`.

The rulings below on the rules reads (1, 3, 4, 7) no longer apply; 2 and 8 stand. Of 5, a red check nobody requires no
longer skips a review, and a skipped head is revived when its required checks pass. Its first part and all of 6 are
obsolete: the rollup cannot identify a requirement nothing has reported on. When it marks no check required, the wait
uses the full check summary and can start after the grace period if the head has no checks.

## Rulings after the plan review (2026-12-13)

These replace the task text they contradict.

1. **A separate port method, not a `LandState` field** (review 2): `PullRequestLander.requiredChecks(RepoRef repo,
   String baseBranch, String head)` returns a `CheckSummary` over the required checks, or null when none are required;
   the default returns null, so GitLab and Bitbucket count every check. Only `ChecksReader` calls it, after `read()`,
   with `LandState.baseBranch()` and the head; the land path and the pull request watch never pay for it, and a rules
   read fault never fails them. The reviewer wrapper in `ProviderClients` (lines 406-412) forwards the new method.
   Task 1's `LandState` change is dropped.
2. **Wake on `check_run` completed too** (review 1): a `check_suite` completes only when every run of the suite does,
   so a required job beside a slow or stuck job of the same workflow would wake nothing. `GitHubCheckEvents` also
   translates `check_run` `completed` into `ChecksChanged` (head from `check_run.head_sha`); the webhook instructions
   and the screen that names the events add "Check runs". Without it the 5-minute sweep still starts the review.
3. **Matching** (review 3): an app id that is null or 0 or below means any app; classic protection with
   `enforcement_level: off` requires nothing; the rules read pages with `per_page=100` to the end, and a page it cannot
   read makes the whole required read fail (read again), never "none"; the base branch is path-encoded (the lander's
   `encodeBranch` becomes shared); a 404 on either read is "none from that source".
4. **Incomplete history** (review 4): when the check-run history was not read to the end, the required summary carries
   the same `history_incomplete` entry, so `ChecksVerdict` holds it as today. Test it.
5. **Spec amendment wording** (review 5): with checks required, `NO_CHECKS` cannot happen (a missing required check is
   PENDING); a red check that is not required no longer skips a review or sets `review: ci-failed`; a head skipped under
   the old rule is revived on its next read when its required checks pass. HISTORY names all three.
6. **Operator docs** (review 6): a required workflow skipped by a path filter reports nothing, so GitHub shows it as
   Expected and the review waits to the timeout, as the merge does; deploy and SCM-MAPPING docs say so.
7. **Statuses** (review 7): a required context matches a commit status of that name from any source; UNVERIFIED
   records that GitHub may still show it as Expected when its source differs.
8. The reason text in `ChecksVerdict` names no forge feature ("required checks", never "ruleset" or "protection").

---

### Task 1: The contract

**Files:** `spire-contract/.../port/PullRequestLander.java` (add `CheckSummary required` to `LandState` as the last
component, null when none), and every `LandState` construction site (tests and fakes pass null). If the file is over 300
lines, the record moves out with no other change first.

### Task 2: The GitHub read

**Files:** Create `spire-scm-github/.../RequiredChecks.java` (reads and parses the two sources into
`Set<RequiredCheck(String context, Long appId)>`), `RequiredCheckSummary.java` (reduces the runs and statuses that
match, with the same `GitHubCheckReduction` rules, plus PENDING for a missing required context). `GitHubPullRequestLander`
calls them with `base.ref` and puts the result on `LandState`; its own size does not grow (extract if needed).

**Tests (WireMock, new class `GitHubRequiredChecksTest`):** a ruleset requiring `build` with `build` green and
`Semgrep OSS` queued gives `required` PASSED with 1 of 1 done, while the whole summary stays PENDING; no rules gives
`required` null; a classic protection `contexts` list counts like a ruleset; a required context with no run is PENDING;
an `integration_id` that does not match the run's app does not count; a 403 on rules gives null (counts all); a 429 on
rules fails the read; a status context matches.

### Task 3: The wait uses it

**Files:** `spire-orchestrator/.../review/checks/ChecksVerdict.java`: `of(...)` takes `state.required()` when non-null,
`state.checks()` otherwise; the reason text (and the log) say which basis was used. Tests in `ChecksVerdictTest` (or a
new focused class): required green with whole pending gives GREEN; required null keeps today's result; required
pending gives PENDING.

### Task 4: Docs

The spec's line 72 and ADR-047's amendment: "On GitHub, when the target branch requires checks (rulesets, or classic
protection where the token can see it), the wait counts only those; with none required every check counts. The land
path still sees every check." HISTORY entry; UNVERIFIED entry (classic protection visibility, GitHub Enterprise
without rulesets, the live proof); docs/SCM-MAPPING.md names the two reads and that no new permission is needed.

### Live test (dev stack, spire-test)

On a spire-test pull request with "Start review: After checks finish": add a ruleset on its target branch requiring
one GitHub Actions job; post a commit status `TEST-optional` as `pending` by hand and never finish it. Push: the review
starts when the required job passes, not at the 60-minute timeout. Then remove the ruleset: the next push waits for
`TEST-optional` as before. All of it runs with the reviewer's own token, which proves that token may read the rollup
and `isRequired`.

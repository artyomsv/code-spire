# Review waits for CI

Status: design, 2026-11-24, operator decisions recorded the same day. Part of #391.

## Why

On the first production reviews the bot reviewed the moment a pull request opened. On code-spire #444 it approved
while CI was still running, and CI then failed. An approval on a red build is wrong, and a review of code CI rejects
anyway spends money for nothing.

## Goal

A per-repository setting **"Start review"**: `immediately` (today's behaviour, the default) or `after checks
finish`. With `after checks finish`, a review of a head commit starts only once every check on that commit has
finished green; a red build gets no review until a new commit (operator decision: option B, skip on red).

## Behaviour with "after checks finish"

1. **Wait.** When a review would start for head H (opened, new commit, re-run), the orchestrator records the review
   as waiting for checks on H and starts nothing.
2. **Wake-up by webhook.** GitHub sends the repository webhook `check_suite` (action `completed`) and `status`
   events. On either, for a head that has a waiting review, the orchestrator reads H's checks at once. The read is
   the one the factory land path already does (commit statuses plus check runs, `GitHubCheckReduction`). The webhook
   only wakes; the read decides, so a forged or out-of-order event cannot start or skip a review by itself.
3. **Fallback polling.** A sweep reads every waiting head's checks every 5 minutes, so a lost or never-configured
   webhook event only delays a review.
4. **No checks.** A commit with no statuses and no check runs is reviewed at the grace read, 60 s after the wait
   starts (a repository without CI must not wait forever; the grace guards against checks that register a few seconds
   late).
5. **Green.** Nothing pending and nothing failed: the review starts as today.
6. **Red.** Nothing pending and at least one check failed: no review runs and nothing is charged. The review is
   recorded as `skipped: checks failed` with the failed check names (dashboard). No comment is posted. With Verdict
   labels on, the pull request is labelled `review: ci-failed` (other `review: ` labels removed). A new commit starts
   a new wait. Re-running CI to green on the same commit reviews it (amended 2026-12-10, ADR-047): the head's
   `check_suite`/`status` webhook, or the sweep (every 15 minutes, for 24 hours after the wait began), reads the
   skipped head again, and a green read of an open pull request revives it through the aggregate (`ReviveReview`,
   trigger `checks-passed`), only while the run that ended last is that very skip (not an operator's Stop), the
   review is not archived, the deployment is not in Observe mode and the author is still allowed. The new round
   follows the current Start review setting: it waits for its own checks, or starts at once under "Immediately"; its
   verdict label replaces `review: ci-failed` if the new round sets one (a Comment assessment sets none, and the old
   label stays). The claim is a `reviving` row the sweep finishes after a crash. (Before the amendment a skipped
   head was reviewed only after a new commit or a dashboard Re-run: one flaky job stopped a review for good, live on
   spired.dev PR 530.) (The label was built and removed on 2026-11-25: a
   skipped run's label has no posted review to tie it to, so a late one could stand beside a newer run's verdict. It
   came back on 2026-11-27 with two guards: the worker reads the pull request's head right before writing and writes
   nothing when it moved past the skipped commit, and labels at most once per skipped run, by a receipt keyed by its
   round. The window left, a Re-run on the same commit racing an in-flight write, is in docs/UNVERIFIED.md; ADR-047.)
7. **Superseded / closed.** A new commit while waiting replaces the wait for the old head (existing supersede rule);
   a closed pull request ends the wait.
8. **Timeout.** Checks still pending after 60 minutes: the review starts anyway, never approves (posted as a Comment),
   and its summary says CI had not finished. With Verdict labels on it sets no `review: approved` (a blocking
   review still labels `review: changes-requested`; ADR-047, amended 2026-11-24).
9. **One resolver per run.** Webhook and sweep may read one wait at once. Claiming the waiting row, keyed by the run's
   round, is the permit to start or skip; a skip ends the run under the review's round lock and only while its round is
   the review's, so it never cancels a started run or a re-run of the same head. A claim survives a crash and the
   sweep finishes it (a FetchDiff may be sent twice, never zero times). The run is admitted in one critical section
   under the review's round lock (pull request events and re-runs alike): the aggregate accepts it, the accepted round is
   recorded as the review's admission row. Completed outcomes stay as terminal rows, and every later write compares
   the round and the stage it observed. Every accepted run, one started at once included, writes its round into the
   review header (`run_round`) with its status and token, once per round: neither a header write of an earlier round
   nor a second initialisation of the same round (the caller and the sweep's readying) replaces it.

## Webhook setup

The Reviewer webhook gains three events: **Check suites**, **Check runs** (since 2026-12-13) and **Statuses**. The dashboard's webhook instructions list
them; an existing webhook without them still works through the fallback polling. All are delivered to repository
webhooks (`check_suite` only for `completed`, which is the one needed; only a completed `check_run` is used).

## Non-goals

- GitLab and Bitbucket (GitHub first; the setting is hidden for them).
- Required versus optional checks: every check counts. **Amended 2026-12-13:** On GitHub, when GitHub marks any of the head's checks required for the
  pull request (`isRequired` in its status rollup, which applies rulesets, app pins, required workflows and classic
  protection itself), the wait counts only those; when it marks none, every check counts. A red check nobody
  requires then no longer skips a review or sets `review: ci-failed`; when GitHub marks none required, a red one still does; a head skipped under the old rule is revived on its next read
  when its required checks pass. A required check that has reported nothing is not in the rollup and is not waited for,
  as before. The land path still sees every check (amended 2026-12-13, after GitHub's own Semgrep code-scanning run
  stayed `queued` for hours and held reviews to the timeout).
- `workflow_run` events: `check_suite` already covers Actions and other check providers.

## Where

- Gateway: accept `check_suite` and `status` on the Reviewer webhook and publish a "checks changed for commit H"
  integration event (repository + head SHA only).
- Orchestrator: the repository setting (next migration), the waiting/skipped state on the review, the wake-up
  handler, the 5-minute sweep, the 60-minute timeout, and the not-approving path for a timeout.
- SCM port: a read of a commit's check summary for reviews, reusing the GitHub land reader.
- UI: the setting beside "Verdict labels"; statuses "Waiting for checks" and "Skipped: checks failed" (status union
  rule in CLAUDE.md); webhook instructions list the two new events.

## Tests (CI only)

Wait then start on green; webhook wake-up starts it without waiting for the sweep; sweep starts it when no webhook
arrives; immediate start with no checks; red skips the review, charges nothing and sets `review: ci-failed` only with
Verdict labels on, once per run and only while the head is the skipped commit; a new
commit after red waits again; supersede and close end the wait; timeout starts a non-approving review; `immediately`
behaves exactly as today; an event for a head with no waiting review does nothing. Live proof on spired.dev with
code-spire.

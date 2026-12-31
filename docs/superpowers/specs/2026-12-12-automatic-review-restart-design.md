# Automatic restart of failed reviews, and its settings

Status: approved by the operator on 2026-12-12, on condition of one more review. That review (11 findings, read against
master `d5b7b58e`) is worked into this text.

Points marked **(call)** are the author's proposals, not the operator's words.

## 1. Intent

On 2026-12-12 three reviews on `spired.dev` failed within minutes and stayed failed until a person would click Re-run:

| Pull request | Harness | Cause in the log |
|---|---|---|
| artyomsv/code-spire#538 | Claude Code, API key | `NO_MODEL_RESPONSE` |
| artyomsv/marauder#274 | Codex, seat | `ARTIFACT_MISSING` |
| stukans/monorepo#1941 | not read | `SALVAGE_FAILED` |

Nodes of the cluster were being restarted at that time (`kured` runs there; node `k3s-worker-04` was cordoned at about
00:52 UTC). That the restarts caused all three failures is likely and **not proven**: the run pods were gone before
their logs were read.

The operator wants such a review to start again without a person, under conditions, a schedule and a window that are set
in Settings → General. Today the schedule and the window of the skipped-review recheck are constants in code.

## 2. Today

- **Skipped reviews** (checks failed): `ChecksWaitSweep` reads a skipped head again every 15 minutes
  (`ChecksWaitDecision.RECHECK`) for 24 hours (`RECHECK_WINDOW`), and a check webhook reads it at any age. Green checks
  start a new round through `SkippedRunRevival`, which is claimed in the database and recovered after a crash.
- **Failed API reviews**: `ResultSaga.onReviewFailed` repeats the pipeline in the same round, up to
  `review.max-attempts`, with a wait of at most 5 minutes, when the failure is retryable.
- **Failed harness reviews**: `HarnessReviewResults.failure` always says `retryable = false`, so the review ends at
  attempt 1 whatever the cause was.
- **Re-run** on the dashboard admits a new round, which has its own run and its own charge identity.

## 3. Goals, non-goals, anti-goals

Goals:

- A review that failed for a cause that can go away starts again by itself, on the same commit, as a new round.
- The operator sets both switches, the interval, the window and the maximum in Settings → General, with no restart.
- The review page says when the next restart is due and which one it is.

Non-goals:

- Runs of other kinds: builds, fixes, factory runs, and replies to comments.
- Reviews with the status `refused` (spending cap, resting seat, no credential). They are decisions, not failures.
- Reviews stuck in `reviewing` with no result. `REVIEW_STUCK` reports them. One such case was found while this design
  was checked, by reading and not by a run: a harness review whose posting fails with a retryable fault is retried in
  the same round, meets its own run id (`AlreadyQueued`), and waits for a result that never comes. It is a separate fix.
- Settings per repository. The settings are for the whole deployment.
- Finding why a run fails on a certain node, or making `kured` wait for a run.

Anti-goals. Each of these makes the feature a failure:

- A restart that repeats a failure only a person can repair, or one with no upper limit. Each restart can be paid.
- Two restarts of one failure, or a restart after a push, a close, an archive, a stop or a Re-run by a person.

## 4. Approaches

1. **A restart job that admits a new round (chosen by the operator).** It works as the skipped-review revival does: a
   row in the database, a sweep, a claim, a new round. Every restart has its own run and its own charge. It outlives an
   orchestrator restart and can wait longer than a node restart takes. It costs a migration and more code.
2. **Make harness failures retryable in the existing retry.** Smaller. It stays in the same round, and its longest wait
   is 5 minutes, shorter than a node restart can be. That a second harness run in one round is dispatched and charged
   correctly is not established. The operator's 10 attempts would also apply to paid runs at once.

## 5. Which failures start again

The operator decided: only failures that can go away; failures that need a person wait for one.

| Failure | Starts again |
|---|---|
| Harness run: `MODEL_UNAVAILABLE` (and its alias `NO_MODEL_RESPONSE`), `ARTIFACT_MISSING`, `SALVAGE_FAILED`, `SANDBOX_LOST`, `RUNTIME_UNAVAILABLE`, `IMAGE_UNAVAILABLE`, `CLONE_FAILED`, `WORKER_FAILED` | yes |
| Harness review or reconciliation: `PROMPT_SAFETY_REFUSED` (2026-12-31) | once per review and commit, subject to the failed-review settings |
| Harness run: every other cause, among them `CREDENTIAL_REJECTED`, `CREDENTIAL_RATE_LIMITED`, `ALL_CREDENTIALS_EXHAUSTED`, `AGENT_FAILED`, `AGENT_TIMEOUT`, `BLOCKED_EGRESS`, `BAD_COMMAND`, `CANCELLED`, `DISPATCH_UNCERTAIN`, `UNCLASSIFIED` | no |
| API review before its posting step, or the worker's prepare step of a harness review: retryable, and the quick attempts are used up or no reviewer account is usable now | yes |
| The same steps: not retryable | no |
| Posting the review (phase `post-comments`), API or harness | no |
| The forge refused the review for a limit of its own on the last try (phase `post-refused`, added 2026-12-28, artyomsv/code-spire#721) | yes, not before the time the forge asked for. Since 2026-12-30 no: the kept review is posted again |
| The worker's finish step of a harness review (phase `harness-finish`) | no |
| Separate agents (phase `agents`): at least one agent failed, and each failed agent had no answer before the deadline, expired before it started, has an unknown outcome, or failed twice on a retryable fault | yes |
| Separate agents: any agent was refused (cap, model, account), failed for good, was not in the plan or has an unreadable answer; or no failed agent is named | no |
| Any failure that marks the reviewer's credential rejected | no |

- The harness rows apply to the canonical cause (`RunFailureCause.of`), so an alias counts as its cause, with one
  exception: `OUT_OF_MEMORY` is `SANDBOX_LOST` by alias and does not start again, because a large change runs out of
  memory again after a paid run **(call)**.
- A rate limit on an API key (`CREDENTIAL_RATE_LIMITED`) stays out **(call)**: a vendor answers a spent budget with the
  same status, and that needs a person.
- An agent that failed twice on a retryable fault gets its own fixed reason, "the call failed twice". Before, it read
  the same as a permanent failure, and the two could not be told apart.
- The list is an allowlist, so a cause added later does not start again until someone decides it **(call)**.
- `ARTIFACT_MISSING` and `SALVAGE_FAILED` are not retryable in `RunFailureCause`, because the same prompt is likely to
  end the same way. The operator wants them here, and the maximum bounds the cost. `RunFailureCause` itself does not
  change: builds use it **(call)**.
- A posting failure stays out **(call)**. The review is paid for, and some comments may be on the pull request. A new
  round clears the stored answer and the posted-comment receipts together, so it would pay again and could post the
  same comments again.
- The finish step stays as it is **(call)**. A transient fault there keeps the paid answer in the dead-letter queue for
  a free replay, and a permanent one would fail again.
- A harness run that was certainly never sent (`DISPATCH_FAILED`) is shown as `refused` today, not `failed`, so it is
  outside this feature **(call)**.
- `AGENT_TIMEOUT` and `BLOCKED_EGRESS` stay out: a large change times out again after a full paid run, and a blocked
  host stays blocked **(call)**.

## 6. Behaviour

**When the vendor rejects the review prompt.** The failed round ends at `harness-review` without a quick retry.
With failed-review restarts enabled, the first eligible refusal schedules one restart after the configured interval.
It counts toward the ordinary maximum and must fit the time window. Other restarts count toward the maximum
without spending this allowance. Review and reconciliation share it. Scheduling spends it even if someone
cancels the restart, switches restarts off or selects **Re-run**. The record survives service restarts and a
return to the same commit. A different commit has its own allowance.

On the first due sweep, the same commit can start a new paid round if the failed round still stands and the
usual gates pass. A second rejection leaves the review failed with no pending restart. Comment `/review` or
select **Re-run** to try again manually. The page shows a due time only for a scheduled restart.

**Scheduling.** Only the saga's own failure path schedules a restart, when a review fails terminally for a cause in
section 5 and the switch is on. It is due one interval later. A refusal ends the aggregate with the same event, so a
restart is never scheduled from that event. The row is written before the aggregate ends, keyed by the review and its
failed round, so a redelivered failure finds its row and schedules nothing new. If that same round and commit are still
reviewing when the sweep claims the restart, it waits another interval within the original window.
The quick retries of API reviews come
first, and a restarted round gets all of them again: its header sets the attempt back to 1.

**The count and the window.** Both belong to one commit of one pull request. The window starts at that commit's first
failure. The maximum counts automatic restarts only. A new commit, a Re-run by a person, or a completed review ends the
series; a later failure starts a new one at 0 **(call for the Re-run and the completed review)**. A round that is skipped
for its checks and revived keeps the series and its count, so a failure and a skip that follow each other cannot loop.
The wait between restarts does not grow: at the defaults the three restarts of a lasting fault are used up in about 45
minutes, and the window limits only restarts that had to wait **(call)**.

**Starting.** When the restart is due, under the review's round lock, the same conditions as for a skipped review
apply: the review still ends at that very failure, it is not archived, the deployment is not in Observe mode, the pull
request is open, and the reviewer's allowlist admits its author. Then the worker's stored claims for that head are
cleared and a new round is admitted. The repository's "Start review: after checks finish" applies to that round as to
any other. Spending caps and the seat rules apply to it as to any review.

**When it cannot start.** A condition that ended for good (a newer commit, a closed pull request, an archive) ends the
series. One that can change (Observe mode, no usable reviewer account, the allowlist) is checked again one interval
later, inside the window, and does not use up a restart **(call)**.

**Exactly once.** The restart is claimed in the database before the round is admitted. A process that dies after the
claim is recovered by the sweep, and never admits a second round for one failure. The aggregate accepts the restart only
while it is failed on that commit in that round, and the new round carries its own trigger, so a recovery never takes a
person's Re-run for its own.
Under the round lock the claimant checks that the persisted row still matches its claim, including the lease
deadline. A delayed claimant whose lease another sweep took over cannot send that round again.

**Late results of the failed round.** Harness and agent results name their round and are dropped. A plain API result does
not: a redelivered one of the failed round can fail the new round, as it can after a Re-run today. It is accepted here,
because an interval is at least 5 minutes, and recorded in `docs/UNVERIFIED.md` **(call)**.

**Cancelling one.** On a failed review with a scheduled restart, the Stop button reads "Cancel restart" and ends the
series. The review stays failed.

**The end.** When the maximum is reached or the window has passed, the review stays failed and waits for a person.

**Settings changes.** They apply to the next sweep. A shorter interval also brings the restarts and the rechecks that are
already scheduled forward. Switching failed restarts off ends the scheduled ones, and switching them on again does not
bring those back. Switching
skipped restarts off stops both the recheck and the check webhook's revival **(call)**. The window limits the recheck
only: while the switch is on, a check webhook still revives a skipped head at any age, as today **(call)**. For a skipped
review the window starts when its wait for the checks began, as today. A restart already claimed is finished when the
aggregate accepted its round; a claim it never accepted ends when the switch is off, and waits while the settings cannot
be read (review of PR artyomsv/code-spire#541). If the settings cannot be read, or the stored value is damaged, nothing new is started in that sweep: the safe answer is the one
that does not spend **(call)**.

## 7. What the operator sees

Settings → General, a new group after "Code review". The text under the window field says that it limits the timed check,
not a CI result that arrives later:

```
Automatic restart
  [x] Skipped reviews, when CI turns green
  [x] Failed reviews, when the cause can go away
      Check every         [ 15 ] minutes
      Stop checking after [ 24 ] hours
      Maximum restarts    [  3 ] for each commit (failed reviews only)
```

| Setting | Default | Accepted **(call)** |
|---|---|---|
| Skipped reviews | on (today's behaviour) | on, off |
| Failed reviews | on | on, off |
| Check every | 15 minutes | 5 to 1440 |
| Stop checking after | 24 hours | 1 to 168 |
| Maximum restarts | 3 | 1 to 10 |

The interval and the window apply to both switches. A value outside its range is refused with a sentence, never changed
silently, and an interval longer than the window is refused too. Only `spire-admin` may read or change them, as for the
other General settings.

The review page and its header note show, for a failed review:

- scheduled: "Failed at harness-review. Restarts at 01:15 (1 of 3)." The time is in the viewer's time zone.
- used up: "Failed at harness-review after 3 automatic restarts. Re-run it when the cause is repaired."
- not restartable: today's note.

The status stays `failed` while a restart is scheduled, so no new status value is added **(call)**. The `REVIEW_FAILED`
attention row is not raised while a restart is scheduled, and is raised when the series ends without a review **(call)**.
The Needs-attention chip and a factory item's `review_failed` still read the status alone, and clear when the restarted
review is posted **(call)**.
The review's timeline records each scheduled and each started restart. **Re-run** works at any time and replaces the
scheduled restart.

## 8. Constraints

- The migration is additive: V139.
- Reviews that failed before the upgrade are not started: they have no scheduled restart.
- The default is on, so after the upgrade a failed review can be paid for up to 3 more times for each commit. The
  upgrade note in `docs/HISTORY.md` says so and names the switch. With separate agents and "fail the review", a restart
  pays again for the agents that had answered.
- The factory's wire records do not change unless the plan shows that they must.
- `docs/DECISIONS.md` gets an amendment to ADR-016 (retry) and ADR-047 (skipped recheck), and `docs/UNVERIFIED.md` an
  entry for what only a live failure can prove.

## 9. Success

- A test for each row of section 5, and for each condition and each end in section 6, with each guard mutation-checked.
- Two sweeps at once, and a crash at each step of a restart, admit one round.
- Live: a review run whose pod is deleted by hand fails, shows its restart time, and is reviewed in a new round with no
  click. With the switch off, the same failure stays failed.

## 10. Left to the builder

The table and column layout, the API's shape, class names, and how much of `SkippedRunRevival` is shared. `ReviveReview`
is not extended: it needs a cancelled run and its reason, so the restart is a record command of its own.

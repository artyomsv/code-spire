# Retry a stuck work item once, when its cause has changed

Status: designed 2026-12-26, corrected the same day after two critical readings; built and tested in CI, live-tried in part (docs/UNVERIFIED.md). artyomsv/code-spire#754, part 2 of 3 (part 1 is artyomsv/code-spire#757). Amends ADR-047 and ADR-048.
Everything here comes from reading the code at `10ab520fb` and from read-only GitHub reads. Nothing was run. The rows of items 693 and 641 were read in production (read only) after the second correction; "Items 693 and 641" says what they hold.

## Intent

A review fix or a land fix that fails hands its item to a person. Nothing looks at that item again, also when the cause is gone or is another one.
The operator wants the system to recover alone, so a handed-over item gets **one automatic try** when something that matters has really changed.

The ticket also names a fault: Recheck cannot repair a conflict that appeared after a check repair, and it says that the conflict was already tried. That was never true.

The rules:

- **One automatic repair for one commit.** At most one starts for each generation and held head, whatever changes later. It comes on top of the one ordinary round of that head.
- **A change is a fact, not a time.** Either the pull request conflicts with a base commit that matters and that nobody merged into this head, or the review of this head passed after the hand-off, or what blocked the land is gone.
- **A person's decision stays.** A cancel, a Stop, a rejected or expired gate, a takeover, a draft and a push by a person are never undone. A person's own Recheck is a decision to go on.
- **The limits stay.** A try is an ordinary build and uses the runs, cost, calls and time of the item. It never merges and never reuses an approval.
- **The same facts give the same answer.** Without a change nothing starts, and the page says what Spire waits for.

### Non-goals

- A separate budget for repairs (part 3).
- Suspended items such as 642 and 721: artyomsv/code-spire#720. Every form of Stop: artyomsv/code-spire#648.
- A push that the forge refused, a parked build and "Push again": artyomsv/code-spire#697.
- An automatic answer to a gate. An automatic land approval.
- Land hand-offs that follow no fix (`land_blocked` and the others in the table): Retry land, as today.
- Red checks that are now red in another way, and a failed run whose own cause passed (a rate limit, a lost worker). See "Limits of this design".

## Approaches

| Approach | Trade-off |
|---|---|
| **Decide in the pull request watch, and do the whole try in one transaction (chosen)** | The watch already reads the head, the conflict and the checks of a batch of at most 20 items every 2 minutes, and drops them. No new sweep, no migration. The item never stands between "tried" and "started" |
| Only put the item back in review, and let the review sweep decide | The first version of this design. A conflict beside a posted review could never start, a Re-run in between could start a paid round, and the item could wait in review with no button |
| A retry table with a due time, like `review_restart` | It fits a retry after a delay. Here time changes nothing. A second source could disagree with the item history (ADR-010) |
| Press Recheck by timer | It repeats the same failure, and `WorkReviewFixHeads.release` frees some heads at each start, so it would build until a limit stops it |
| Start from the `push` webhook of the base branch | Faster, but it needs `Pushes` in the FACTORY webhook, and the pull request must be read anyway. It can come later as a hint |

## The rule

### What counts as a change

| Change | Test | What starts |
|---|---|---|
| **New conflict** | The live pull request is `dirty` at base commit T, no round or land fix of this head merged T, and, when one merged an older base X, the move X..T changes a file that the pull request changes too | One `conflict` batch on the held head. A build |
| **Review passed** | At review only: the review of the held head is posted, complete, not degraded, nothing blocks, and the item's execution has no `reviewId`. The pull request is not `dirty`, not a draft, and its merge state is known | The review phase completes and a land gate opens. No build |
| **Land is clear** | At land only: merge state `clean`, `unstable` or `has_hooks` (`WorkLandDecision.MERGEABLE`), checks `PASSED`, and the posted review of the head does not block | A new land gate, as Retry land opens it. No build |

- **Only files that matter.** In a busy repository the base moves during nearly every repair. Without the file test each failed merge would be paid for twice. A conflict after a round that merged no base (findings, checks) needs no file test: nobody tried it.
- A list that the forge cannot give in full (more than 300 files) counts as "touches". A read that failed is no change.
- **`reviewId` tells news from history.** `WorkExecution.reviewed` sets it when the review phase completed. An item that land handed over has it, so a failed land repair does not come back as "review passed" for the review it had before.
- A round that never ran merged nothing: one with a limit reason, and one with `review_fix_stopped` and a note of `WorkLimitStop.FIX_STOPS`. They do not count for T or X.
- `LandState.baseSha` is the real tip of the base only for `dirty` and `behind`, so it is read for `dirty` only.
- A live head that differs from the held head starts nothing: nobody verified that commit, and it may be a person's.
- "New conflict" is asked first. A pull request that conflicts never goes to a land gate by itself.

### Per hand-off reason

| Reason | By itself | Without a change |
|---|---|---|
| `review_fix_checks_left`, `_checks_unreported`, `_checks_insufficient`, `_checks_unlocated` | New conflict; review passed | Recheck, where it is offered today |
| `review_fix_conflict_left`, `_conflict_run_failed`, `_merge_missing` | New conflict with a base move that touches the pull request; review passed | Recheck repeats the last two. A person resolves `conflict_left` |
| `review_fix_run_failed` | New conflict; review passed. Never when a person cancelled the run | A person decides |
| `review_fix_already_made`, `_conflict_already_tried` | New conflict; review passed | A person decides. A person's Recheck or Raise limits always came before these two |
| `review_fix_findings_left` | Review passed | A person decides: the fixer called a finding that blocks wrong, and a merge does not answer that |
| `review_fix_stopped`, note `publication_failed`, not cancelled by a person | New conflict; review passed | A person decides |
| `review_fix_stopped`, no note, or any other note | Never | A person decides; Recheck or Raise limits as today |
| `review_fix_protected_paths` | Never | A person judges the files; Recheck as today |
| `review_fix_item_limit_reached`, `_conflict_limit_reached` | Never | Raise limits continues the item |
| `review_fix_head_moved`, `_manual_fix_pushed` | Never | A person decides |
| `review / active / review_blockers_open`, Review `auto` (not a hand-off) | New conflict | A person's Recheck or Raise limits leads here, and today only Stop leads out |
| `land_fix_run_failed`, not cancelled by a person; `land_fix_stopped` with note `publication_failed`, not cancelled by a person | New conflict; land is clear | Retry land |
| `land_fix_stopped`, any other | Never | Retry land or Stop land |
| `land_fix_review_blocked`, `land_fix_attempts_exhausted` | Never | Retry land |
| `land_item_limit_reached` | Never | Raise limits |
| `land_head_moved`, `land_pr_draft`, `land_merge_refused`, `land_merge_method_not_allowed`, `land_blocked`, `land_checks_timeout`, `land_checks_not_code`, `land_account_unavailable`, `land_read_failed`, `land_policy_changed` | Never: they follow no fix | Retry land |
| `suspended`, `stopped`, an open gate, `run_usage_unknown` | Never | As today |

### Whose stop it was

The system cancels runs itself. A hand-off writes a hold (`WorkRunHoldOutbox`), the run worker ends the parked build, and the row becomes `cancelled` seconds later. So `cancelled` alone says nothing. A **person** ended the round when one of these is true for a run of the round (`factory_run.work_item_id`, kind not `FIX`, started since the round):

- it has a `run_cancel` row;
- it is `cancelled` and `work_ready_at` is null: it was stopped while it worked;
- the round is `review_fix_stopped` with no note (the `cancelled` branch of `WorkReviewFixes.blockedBuild`).

A hold row is not a sign: the outbox writes one for every run of the item.

A person's stop counts while the item waits in the hand-off that it caused. A Recheck after it is that person's decision to go on.

**A failed push needs no other proof than the branch.** Guard 3 asks that the live head is the head that the item holds, so no push of the round stands on the branch, whatever `factory_run.failure_facts` says or does not say. Guard 4 asks that every `work_delivery_effect` is settled. A push that would still arrive later is refused by its lease or makes the lease of the new try fail; both end in a hand-off and never overwrite a commit. One fact speaks against it: `failure_facts` with `pushed: true` while the head did not move. Then somebody moved the branch back, and a person decides.

### Guards

All must hold. The watch checks them first without a lock, and then again under the locks:

1. The item stands in a state that the table allows, with no open gate and known usage.
2. Review mode is `auto`. For "review passed", "land is clear" and a conflict at land, land mode is `approve` too, as `WorkLandRetry.refusal` asks.
3. The pull request is open and **not a draft**, and its live head is the head that the item holds. `WorkReview.ensureMarkedReady` marks a draft ready once for each attempt, so a try would undo a person who set it back.
4. **Settled:** no run of the item and no `/fix` of the pull request is `queued`, `running` or `dispatch_uncertain`; none is `awaiting_delivery` without a hold row; no run of the round has a `pushed_ref`; the round has no `fixed_head` and is not `fixing`; every `work_delivery_effect` of the item is `delivered` or `refused`. `WorkReviewFixRows.manualFixHolds` answers for `/fix`.
5. No review of this head runs now (`review_in_progress`). It is looked at again at the next pass.
6. No earlier mark of the same kind for this generation and head.
7. At land: fix attempts are left (counted `LAND_FIX_REQUESTED` < `fixAttempts` of the repository) for a repair.

**A used-up limit** is tested on the stored policy before anything is paid: `limitReachedKeepingExecution` for a repair, `limitReached(limits, "review")` for the other two. When it is reached and a change is there, the item is handed over again with `review_fix_conflict_limit_reached`, `review_fix_item_limit_reached` or `land_item_limit_reached`. Then Raise limits is offered, and the table says "Never", so this happens once. No round, no mark, no ticket read. The latest land row gets the reason and the limit as its note.

## Why it cannot loop

The mark is a fact of the item, `AUTOMATIC_RETRY`, in the event history. It is written in the transaction that starts the build or opens the gate.

- For one generation and one held head there is at most one repair mark and one continue mark. Only a repair mark leads to a build, to one batch.
- A new head exists only after a build that pushed. Each build is counted against the limits of the item, so the number of heads is limited, and with it the number of tries.
- A base branch that moves ten times gives one try. A person's Recheck does not give a new one.
- **Restart and two orchestrators:** the mark and what it starts are one commit. The second orchestrator waits for the item lock, reads the history again and finds the mark.
- A continue mark ends at a land gate, so each further turn needs a person's approval.
- What did not start is remembered in memory for 15 minutes, for the same item revision, head, base commit, merge state and policy revision: a failed ticket or file read, a label that is gone, a mode that changed. So an item that qualifies and cannot start costs about 16 ticket requests an hour for each orchestrator, and not 120. A restart forgets this.

## State and event model

No migration. No new component of `WorkItemEvent`. If one becomes necessary, use V186 or higher: master ends at V183, and artyomsv/code-spire#720 uses V183 to V185.

`AUTOMATIC_RETRY` keeps the execution, so the head is in the event. Its phase is `review` for a repair and for "review passed", and `land` for "land is clear". The reason names the change, the correlation is `auto-retry:<head>:<repair or continue>`, and "once" is read from the history under the lock, never from the correlation.

| Reason | Kind | The events after it, in the same transaction |
|---|---|---|
| `retry_new_conflict`, `retry_land_conflict` | repair | `PHASE_STARTED` review (not when review is active already), `REVIEW_FIX_REQUESTED`, `PHASE_STARTED` build |
| `retry_review_passed` | continue | `PHASE_STARTED` and `PHASE_COMPLETED` review with `execution.reviewed(reviewId)`, `GATE_OPENED` land |
| `retry_land_cause_gone` | continue | `GATE_OPENED` land, from `WorkItemLifecycle.retryLandGate` with that milestone, because `LAND_RETRY_REQUESTED` names a person |

The review attempt of a repair is needed: its id is the id of the batch. `REVIEW_FIX_REQUESTED` makes the item hold its pull request, so Stop works and Readmit is refused, as for every batch.

## The automatic try, step by step

New class `WorkAutomaticRetries`, called from `WorkPullRequestWatch.converge` where that method returns today for an open pull request. It gets the `LandState` that was already read.

1. The state is not in the table: return. One check on the loaded item.
2. Read the history, the rounds of the head, their runs and the review row. Apply the guards and the table. No remote call.
3. Compare with the `LandState`. No change: return. Most passes end here.
4. An older base X was merged: ask what the base changed from X to T, in both directions because a base can be reset, and what the pull request changes (at most 3 requests, remembered for each head and T). It touched nothing: return.
5. A limit is used up: hand over as above, return. After step 4, so that a move that is no reason to build does not take the item from what it waits for.
6. `transitions.observe(sourceId, issue)`, about 4 ticket requests, and `WorkReviewFixModel.sameModel`. For a clear land also the merge methods of the repository. Then read the pull request again: a person may have made it a draft meanwhile.
7. Take the locks in the order that exists: `ReviewRoundLock`, source and policy rows, item, review-fix lock, then `review_status FOR SHARE`. Never take the round lock inside the item lock.
8. Read all again under the locks. `transitions.current` must hold. Decide the item **on the observed policy**, as `WorkReviewRecheck.restart` does, and test mode and limits on that result.
9. Write the mark and what follows it. When the result is not `build / active`, or for a continue mark not an open land gate, throw, so that all of it rolls back, and remember it.

A repair is a `conflict` batch only. It merges the base into the held head, is verified, is pushed with that head as the lease, and is reviewed. It does not carry the failed checks or the open findings: a check that the last fixer could not repair would hold the merge back again. The new head gets its own CI run, review and ordinary round.

When a person pushes meanwhile, the forge refuses the push and the takeover rule applies as today. The run worker may already have dropped the earlier held build; a try never uses it.

A batch that started from land is a review fix. When it fails, the item waits at review, with Recheck and Stop, not at land.

## The Recheck fault

One rule for a person's Recheck, for Raise limits and for the automatic try: **a round answers a conflict only when it merged this base commit.**

**Path A, Recheck from `review_fix_checks_left`.** `WorkReviewRecheck.replace` refuses each repair that has a base, and `WorkReviewFixes.checks` reads the refusal as "made".

**Path B, Recheck from `review_fix_already_made` or `review_fix_conflict_already_tried`.** Neither is a `candidate`, so the ordinary Recheck runs. `WorkReviewFixHeads.made` then finds the check round and ignores its kind and its `base_tip`. This is what item 693 met.

The corrections:

1. With a base, a head is used only by a round that is not superseded and has `base_tip` = this tip, or by one that is not settled (guard 4). Without a base every round counts, as now.
2. The older round becomes `superseded` in the transaction that inserts the new one. The unique index of V162 needs that. **Not when a limit stops the start:** then no row is inserted and the old round stays.
3. **The head keeps its memory.** Without a base, `made` also counts a superseded round with no `base_tip` and no limit note when a later round of the same head has a `base_tip`. That is a round that a conflict replaced. Else a conflict that goes away would give the same checks or findings a second round. `replace` and `release` supersede in other cases, and those stay free.
4. `checks` with a base does not ask `replace`. The proof in `replace` protects a second build for the same checks, and stays for that.
5. The reason: `review_fix_conflict_already_tried` only when a round of this head merged this base commit. Else `review_fix_already_made`.
6. `WorkReviewRecheck.resume`: a review that waits on a conflict takes the ordinary path. Today it answers 409 `review_fix_already_made`.

A person's Recheck asks for no file test and is not counted. It repairs the conflict together with the failed checks when they are located, as the ticket asks.

**A difference from the ticket:** after `review_fix_conflict_run_failed`, a Recheck with the same base builds again, because `release` frees that head since artyomsv/code-spire#694. It does not answer "already tried". After `conflict_left` it does.

**A conflict beside a posted review that blocks.** A Recheck leads to `review_blockers_open`, because the findings had their round. The watch then starts the conflict repair, once for the head, when its batch is read.

## Screen and history

`WorkItemResource.View` gets one nullable component, `automaticRetry`. It is computed for `GET /{id}` only, without a remote call, from the same functions as the watch; the list and every other state get null.

```java
/**
 * @param state waiting, used, limit or person
 * @param waitsFor of conflict, base_files, review, land; empty unless waiting or used
 * @param change the reason of the repair mark, for used
 * @param at when, for used
 */
public record AutomaticRetry(String state, List<String> waitsFor, String change, Instant at) {}
```

`waitsFor` names only what the rule can still start now. `base_files` stands in place of `conflict` when an older base was merged already. `used` is for a repair mark only, and may still name `review` or `land`.

| Element | Text |
|---|---|
| `waiting` | "The factory goes on by itself when one of these happens. It looks at a batch of items every 2 minutes, so with many items it can take longer. Until then nothing runs." and one line for each value |
| … `conflict` | "The pull request conflicts with its base branch: Spire starts one repair." |
| … `base_files` | "The base branch changes a file of this pull request and still conflicts: Spire starts one repair." |
| … `review` | "The review of this commit passes: Spire asks for the land approval." |
| … `land` | "The checks pass and nothing blocks the merge: Spire asks for a new land approval." |
| `used` | "Spire already started one more repair on this commit by itself, on `<time>`, because `<change>`. It starts no other one on this commit." and the lines that are left |
| `limit` | "A limit of this item is used up, so Spire cannot go on by itself." |
| `person` | "Spire does not try again by itself. A person must decide." |
| History, `AUTOMATIC_RETRY` | "Spire tried again by itself: the pull request conflicts with its base branch" / "Spire went on by itself: the review of this commit passed" / "Spire went on by itself: nothing blocks the merge any more" |
| Round list | "A later round replaced this one", from the new field `superseded` of `Round` |
| `review_fix_conflict_already_tried` | "The factory already tried to merge the base branch into this commit, and it did not succeed. Resolve the conflict by hand, or stop the item." |
| `review_fix_already_made` | "The factory already made its one repair on this commit. See the round under Review. Repair the branch by hand or stop the item." |
| `review_fix_stopped`, `land_fix_stopped` | The cause from the note: `publication_failed` "The push did not succeed", `gate_rejected` "The verify gate was rejected", `gate_expired` "Nobody answered the verify gate in time", no note on a review round "The run was cancelled". An unknown note gives today's text |
| The two review limit reasons | They name the limit from `limitStop`, because a hand-off on a used head writes no round |

Items that wait now with the old false `review_fix_conflict_already_tried` show that text until the first pass. The line under it is true at once.
The buttons do not change. The bell gets no row for a review hand-off here. It has none today, and that stays a follow-up.

## Forge and tracker requests

| Step | Requests |
|---|---|
| Noticing a change | 0 more. The watch already reads each waiting pull request: at least 3 requests a pass, 4 with a conflict |
| The file test | 2, once for each head and base commit, and only after a merge that failed |
| Starting a try | About 4 ticket reads. When the try cannot start: again after 15 minutes |

With more than 20 delivered items a change is noticed later: every `ceil(N/20) x 2` minutes. The watch has no budget and no low mark, as before.

## Failure cases

| Case | What happens |
|---|---|
| The pull request cannot be read, or its merge state is `unknown` | Not a change |
| The tracker, the policy or the file lists cannot be read | No mark. Again after 15 minutes |
| A person pushes, stops or rechecks between the read and the lock | The item differs under the lock: nothing is written |
| A Re-run of the review is admitted meanwhile | The review row under the lock is not a posted result: nothing is written |
| The base moves again after the read | The batch merges the commit that was read. The next head may conflict again, and that is a new head |
| The repair fails, or leaves the conflict | Handed over with its true reason, `automaticRetry` is `used` |
| A crash after the commit | The build dispatcher and the gate go on from the database |
| An old orchestrator runs beside a new one | The old one still gives the false "already tried". Stop the old ones first |

### Limits of this design

- Checks that are still red, but in another way, are not noticed. No fingerprint of them is stored. Recheck.
- Red checks that a new base commit would repair are not noticed while there is no conflict.
- A run that failed for a cause that passed by itself (a rate limit, a lost worker) is not tried again without one of the three changes.
- A head has one repair mark. After it, a new conflict that matters waits for a person.
- The new land gate can expire, and the item then stops with `gate_expired`, as at every gate. A handed-over item does not expire today (question 1).
- A repair costs a second build when the checks are still red after the merge.

## Items 693 and 641 after the release

Read in production on 2026-12-26 (0.6.0):

| Item | Last round | Its run | Pull request |
|---|---|---|---|
| 693 | `checks`, `review_fix_checks_left`, head `5bea6906`, no `base_tip`, not superseded | `cancelled` with `work_ready_at` set, a hold row and no `run_cancel`: the system's own cancel | artyomsv/code-spire#697, head `5bea6906`, `dirty` |
| 641 | `findings`, `review_fix_stopped`, note `publication_failed`, head `379ecd36` | `failed`, `WORKER_FAILED`, delivery `refused`, no `failure_facts`, no `run_cancel` | artyomsv/code-spire#648, head `379ecd36`, `dirty` |

Both get **one conflict repair by themselves** a few minutes after the release, without a click. The rounds that Recheck and the watch find are the ones that the rule was written for.
Both repairs may well fail: 39 and 33 files conflict, and their migration numbers collide with master, which no conflict mark shows. The item then waits for a person with a true text. An item with no builds left asks for Raise limits.
The review of 641 is posted and blocks. When its repair pushes, the new head is reviewed and the findings get their ordinary round.

Neither item is a good first live proof. Prove it on `artyomsv/spire-test` with a small conflict first.
Every other item that waits and qualifies also gets its one try in the first passes, so several builds can start together. The slots and the limits bound them.

## Relation to the open pull requests

- **Merge this before artyomsv/code-spire#697.** That one deletes `WorkReviewFixHeads.release`, adds another class named `WorkReviewRecheck`, and writes the rule "only an explicit Recheck supersedes a round". It must be reworked on top. When it parks a finished build, a parked build must be a guard here.
- artyomsv/code-spire#648 moves code out of `WorkItemTransitions`. So the new decision is in its own classes.
- artyomsv/code-spire#735 adds a component to `WorkReviewStatusReader.Observation`. New code here reads it and does not construct it.

## Implementation plan

`C` = `spire-contract/src/main/java/dev/codespire/contract/work`, `P` = `spire-contract/src/main/java/dev/codespire/contract/port`, `G` = `spire-scm-github/src/main/java/dev/codespire/scm/github`, `O` = `spire-orchestrator/src/main/java/dev/codespire/orchestrator/work`, `U` = `spire-ui/src/components/work-items`. Tests stand beside them. CI runs all tests; nothing runs on the host. Each new guard gets a mutation check before the last review round.
Files stay under 300 lines (`.ts` and `.tsx` 250). `WorkReviewFixes` has 299 and `workReasons.ts` has 250, so both must give something away first.

Three people can work at the same time. **What they share is fixed here:** the record `AutomaticRetry` with its state and `waitsFor` values, the field `superseded` (boolean) at the end of `WorkReviewFixResource.Round`, the milestone `AUTOMATIC_RETRY`, and its four reasons.

| Part | Tasks | Order |
|---|---|---|
| Backend | 1, 2, 3, 4 | One after the other |
| Screen | 5 | From the start, with fixtures in the shape above |
| Documents | 6 | From the start; the live proof last |

### Task 1 (backend): the Recheck fault

- `O/WorkReviewFixHeads.java`:
  - `static boolean made(Connection c, WorkItemEvent item, String head)`: also counts a round that a conflict replaced (correction 3).
  - `static boolean usedFor(Connection c, WorkItemEvent item, String head, WorkReviewFixRows.Base base)`: correction 1.
  - `static boolean merged(Connection c, WorkItemEvent item, String head, String tip)`: a round that ran merged this tip, superseded or not.
  - `static void supersede(Connection c, WorkItemEvent item, String head)`.
  - `static final String SETTLED`: guard 4 as one SQL condition.
- `O/WorkReviewFixes.java`: `checks` and `start` use them. Move `CheckRepair` and the choice of the reason to `O/WorkReviewCheckRepair.java` (new).
- `O/WorkReviewRecheck.java`: `resume` and the comment of `replace`.

| Test (`WorkReviewNewConflictIT`) | Asserts |
|---|---|
| `aConflictAfterChecksWereLeftIsRepairedByRecheck` | Path A: `checks_left`, then `dirty`, Recheck: a second round with `base_tip` and the located check, the first is superseded, 3 runs in all |
| `aConflictIsRepairedAlsoFromAlreadyMade` | Path B: the item first reaches `review_fix_already_made`. Fails when only path A is corrected |
| `aConflictFalselyCalledTriedIsRepaired` | The state that 693 has now, made by appending that hand-off, with the hold answered `CANCELLED` |
| `anotherBaseCommitIsAnotherConflict` | `conflict_left` at tip X, base now Y: a new round. Its pair with the same X is the existing `aRecheckOfAConflictTheFixerLeftRepairsNothing` |
| `twoRechecksOfANewConflictStartOneRound` | At the same time, for `checks_left` and for `already_made`: one 200, one 409, one round, one run |
| `aRoundThatMayHavePushedIsNotReplaced` | Parameters: `pushed_ref`, an unsettled delivery, a running `/fix`. No round, no run |
| `theConflictIsNamedAsTriedOnlyWhenThisBaseWasMerged` | An unsettled check round with a conflict gives `review_fix_already_made` |
| `aWaitingConflictIsNotRefusedByRecheck` | Not 409 when the review waits on the conflict |
| `aConflictThatGoesAwayGivesNoSecondCheckRound` | A check round, replaced by a conflict round that failed, then no conflict and red checks: Recheck gives `already_made` and no run |
| `aLimitKeepsTheRoundItCouldNotReplace` | Runs used up at the Recheck: no new row, the first round is not superseded. After Raise limits and with the conflict gone: no second check round |

Must stay green unchanged: `WorkReviewConflictGuardIT`, `WorkReviewCheckRaceIT` (all, with `aPostedBlockerCannotReuseTheHeadOfAnAttemptedCheckRepair` and `aSkipAfterAnAttemptedFindingsBatchKeepsTheOriginalRound`), `WorkReviewRecheckIT`, `WorkReviewCheckHandoffIT.failedRepairCannotBeRedispatchedOnRecheck`, `WorkLimitRaiseReviewIT.aCancelledFixIsNotOffered`.

### Task 2 (backend): the rule and what it reads

- `C/WorkAutomaticRetry.java` (new, pure):
  - `enum Change { NEW_CONFLICT, REVIEW_PASSED, LAND_CONFLICT, LAND_CLEAR }`, each with its reason and its `Kind` (`REPAIR`, `CONTINUE`);
  - `record Ended(String note, boolean byPerson, boolean claimsPush)`: how the round or land fix of the hand-off ended;
  - `static Set<Kind> allowed(WorkItemEvent item, Ended ended)`: the table. An unknown reason throws in the test and gives an empty set in production;
  - `static Optional<WorkItemEvent> used(List<WorkItemEvent> history, String head, Kind kind)`;
  - `static WorkItemEvent marked(WorkItemEvent item, Change change)`.
- `P/PullRequestLander.java`: `LandState` gets a last component `Boolean draft`, null when the read does not say, and keeps the shorter constructor. `G/GitHubPullRequestLander.java` fills it from `draft`.
- `P/DiffSource.java`: `default Optional<Map<String, String>> fetchChangedFiles(RepoRef repo, String base, String head)`, each path with the content id at `head`, so that a file with the same content on both base tips is no move; empty when the forge cannot give the whole list. `G/GitHubDiffSource.java`: `compare/{base}...{head}`, `files[].filename` and `previous_filename`, empty at 300 files. It uses the metered client.
- `O/WorkAutomaticRetryFacts.java` (new): rounds, runs, land payloads (`WorkLandFixes.mergedBases(Connection c, WorkItemEvent item, String head)`), guards 1, 2 and 4 to 7. Database only. Used by the watch and by the view.
- `O/WorkBaseMove.java` (new): `boolean touches(WorkItemEvent item, String merged, String tip)`: the paths of `merged...tip` against those of `tip...head`.

| Test | Asserts |
|---|---|
| `WorkAutomaticRetryTest.everyHandOffReasonIsDecided` | Iterates both reason sets, asserts that they are not empty, and fails for a reason without a row |
| `…aStopIsAllowedOnlyForAFailedPublication` | `publication_failed`: yes, also when the run does not say whether it pushed. With `pushed: true`, or a person's cancel: no. Null, `gate_rejected`, `verify_stopped_by_operator`, `gate_expired`, `publication_permit_expired`, other text: no |
| `…aRunAPersonCancelledIsNotAllowed` | `run_failed` and `land_fix_run_failed`, each with its pair that is allowed |
| `…aMarkCountsForItsHeadGenerationAndKindOnly` | Another head, generation or kind may try |
| `WorkAutomaticRetryFactsIT.theHoldOfAHandOffIsNoPersonsCancel` | `cancelled` with `work_ready_at` and a hold row: not a person. With a `run_cancel` row: a person. `cancelled` without `work_ready_at`: a person |
| `WorkBaseMoveTest` | Touching, not touching, a renamed file, a list that is not whole (touches), a failed read (throws) |
| GitHub module tests | `draft` true, false and absent; 300 files give an empty answer; a rename gives both names |

### Task 3 (backend): the try

- `O/WorkAutomaticRetries.java` (new): `void consider(WorkItemEvent item, PullRequestLander.LandState pullRequest)`: the nine steps and the memory of what did not start.
- `O/WorkPullRequestWatch.java`: one call. `O/WorkReview.java`: `ruleOf` package-private, and "nothing blocks" taken out of `posted` for both callers.
- `O/WorkReviewFixes.java`: `Outcome startConflict(Connection c, List<EventEnvelope> history, ConflictStart start)` with `record ConflictStart(String reviewId, WorkReviewFixRows.Base base, boolean sameModel)`. It supersedes and inserts through task 1, for review and for land.

All tests below answer the hold of the hand-off with `CANCELLED` before `watch.check()`, as the run worker does.

| Test (`WorkAutomaticRetryIT`) | Asserts |
|---|---|
| `aNewConflictStartsOneRepairWithoutAPerson` | `checks_left`, `watch.check()`: one mark, one `conflict` batch, one run |
| `aConflictBesideAPostedReviewIsRepaired` | `run_failed` of a findings round, posted blocker, `dirty`: one batch. `findings_left` in the same place: nothing |
| `aFailedPushIsRepairedWithoutAPerson` | The state of item 641: a findings round, `publication_failed`, run `failed` with no `failure_facts`, delivery `refused`, a posted review that blocks, `dirty`: one conflict batch. Its pair with a `run_cancel` row: nothing |
| `aRecheckedStopIsRepairedOnce` | A round that a person cancelled: nothing. After Recheck, `review_blockers_open`: one batch |
| `theSameFactsStartNothing` | `conflict_left` at X, still X: two checks, no event, no ticket read, no file read |
| `aBaseMoveThatTouchesNothingStartsNothing` | The base moves by an unrelated file during the repair: no build, and the file lists are read once in two checks. Its pair with a shared file starts one |
| `aBaseThatKeepsMovingGivesOneTry` | X, then Y, the try fails, then Z with a shared file: no second mark, no run |
| `aRecheckDoesNotRenewTheTry` | A person's Recheck in between, then a new base: nothing |
| `twoWatchesStartOneRepair` | Both pass the first check, then a barrier: one mark, one run |
| `aPersonsPushAndAPersonsDraftAreLeftAlone` | Another live head; a live draft: nothing, and no `markReady` call |
| `aRunningManualFixIsWaitedFor`, `aRunningReviewIsWaitedFor` | Nothing while it is live, one try after it |
| `aPassedReviewOpensTheLandGateWithoutABuild` | `checks_left`, then a posted review without blockers: one transaction, a land gate, run count unchanged |
| `aBlockingReviewOrAConflictOpensNoGate` | A blocker; a clear review of a `dirty` pull request at a base that was merged: no gate |
| `aRerunAdmittedMeanwhileWritesNothing` | Between the read and the lock: no event |
| `aUsedUpLimitIsNamedOnce` | Runs, then cost: the limit reason, Raise limits offered, no round, no mark, no ticket read in two checks |
| `aTryThatCannotStartIsRememberedFor15Minutes` | Parameters: 502 from the tracker, the label is gone. No mark, no request in the next check, one more after 15 minutes |
| `theTryIsDecidedOnThePolicyOfNow` | A profile saved while the item waited: the build starts on it. Review `approve` in it: nothing |
| `landOffOrAnUnknownMergeStateStartsNothing` | One guard each |

| Test (`WorkAutomaticLandRetryIT`) | Asserts |
|---|---|
| `aConflictWithANewBaseIsRepairedAndAsksAgain` | One conflict batch from the approved head; after the review a new gate with another id; no merge call |
| `aHandedRoundOnTheLandedHeadDoesNotBlockTheRepair` | An older review round on the same head: it is superseded, one batch, no database error |
| `aFailedRepairFromLandAsksForNothing` | The batch fails: handed over at review, then two checks give no event |
| `theBaseOfTheLastLandFixStartsNothing` | The payload has the live tip |
| `aLandThatIsClearAsksAgain` | `clean` and `PASSED`: a new gate, no run, no merge call. `blocked`, `draft`, `behind`, pending checks: nothing |
| `spentFixAttemptsStartNoRepair` | `fixAttempts` 1 and one used |
| `aStoppedLandFixOfAPersonStaysHanded` | Note `gate_rejected`; a `run_cancel` row |
| `theRepairCanBeStoppedAndNotReadmitted` | While it builds and after it failed |

### Task 4 (backend): the view, and Retry land on a closed pull request

- `O/WorkItemResource.java`: `automaticRetry`, filled in `get` only. `O/WorkReviewFixRows.java` and `O/WorkReviewFixResource.java`: `superseded`.
- A leftover of artyomsv/code-spire#757: `WorkItemControl.retryLand` checks the head only, so it opens an approval for a closed pull request. Move `WorkLimitRaises.pullRequestHead` to `O/WorkLandReads.java` and use it in both: 409 `retry_land_unavailable`.

| Test | Asserts |
|---|---|
| `WorkAutomaticRetryViewIT.theViewSaysWhatTheRuleDoes` | For each state, the view and one `watch.check()` agree: `person` and `used` start no build, each value of `waitsFor` starts with its change and with no other |
| `…aUsedUpLimitIsNotCalledWaiting` | `limit` |
| `…theListCarriesNoRetry` | Null in the list |
| `WorkLandRetryIT.aClosedPullRequestOpensNoGate` | Closed and merged, each with the right head: 409, no gate |

### Task 5 (screen)

- New: `U/AutomaticRetry.tsx`, `U/automaticRetryReasons.ts`, `U/landReasons.ts` (taken out of `workReasons.ts`, which is full).
- Changed: `U/workItemDetailTypes.ts` (`automaticRetry?: { state: 'waiting' | 'used' | 'limit' | 'person'; waitsFor: string[]; change: string | null; at: string | null } | null`), `U/workPreparationApi.ts` (`superseded`), `U/WorkItemDetail.tsx`, `U/ReviewFixRounds.tsx`, `U/reviewFixReasons.ts`, `U/workReasons.ts`.

| Test | Asserts |
|---|---|
| `AutomaticRetry.test.tsx` | Each state and each value of `waitsFor`; `used` with a value left; nothing for null or a missing component; an unknown value is left out |
| `ReviewFixRounds.test.tsx`: a superseded round | The line is shown for that round only |
| `workReasons.test.ts` | Each new reason has a text; each known stop note has a sentence, and an unknown one gives the old text |
| `WorkItemDetail` history | `AUTOMATIC_RETRY` is a sentence and names no person |

### Task 6 (documents, fragment, live proof)

| Document | Change |
|---|---|
| `docs/CONTRACT.md` | "Review fix": the rule per base commit, `superseded`, the new section "Automatic try" with the table; "A conflict" and "Recheck after an unresolved check"; `automaticRetry` in the item view; `fetchChangedFiles` and `draft` in the ports |
| `docs/factory/AUTONOMY.md` | The review fix loop and land: what starts by itself and what waits for a person |
| `docs/DECISIONS.md` | ADR-047 (one automatic try, one round per base commit) and ADR-048 (an automatic try after a land fix always ends at a new gate) |
| `docs/DATA-MODEL.md` | `work_review_fix`: when a round is superseded, and when a superseded one still counts |
| `docs/factory/REQUEST-BASELINE.md` | The watch, which has no row today, and the cost of a try. Computed from the code, marked "not measured" |
| `docs/HISTORY.md` | The milestone, and in "Upgrading from v0.6.1": stop every old orchestrator first; waiting items may start by themselves |
| `docs/UNVERIFIED.md` | Built, not live-proven; land and the limits above by fakes only. Also: two raised limits above 2^53 - 1 compare as equal in the browser |
| `CLAUDE.md` | One status bullet |

Changelog fragment `changelog.d/added-retry-stuck-items.md`:

```markdown
---
headline: A stuck work item tries again by itself, once, when its cause changed
refs: artyomsv/code-spire#754
---
- A work item that waits after a failed repair now starts one new repair by itself when its pull request has a new conflict with the base branch. When the review of the commit passes later, or nothing blocks the merge any more, it asks for the land approval without a build.
- Spire starts at most one such repair for one commit, inside the limits of the item. It never restarts what a person cancelled, stopped or rejected, and a merge still needs your approval.
- Recheck now repairs a conflict that appeared after a repair of failed checks. Before, it said that the conflict was already tried.
- The page of the item says what Spire waits for, what it tried, and when a person must decide.
- Retry land no longer asks for an approval when the pull request is closed or merged.
- After the update, items that already wait may start a repair within minutes. Stop every old orchestrator first. See docs/HISTORY.md, "Upgrading from v0.6.1".
```

Live proof on the local dev stack with `artyomsv/spire-test`: a check repair that leaves a check, a commit on `main` that conflicts, no click. Then a commit on `main` that touches another file, after a conflict that was left: nothing. Record the rounds, the mark and the request count.

## Moved out of this pull request

- The form of Raise limits does not warn about a second used-up limit when runs or steps are used up beside the named one. A small pull request of its own.
- The digest for limits above 2^53 - 1. No real policy has such a number, so it is only recorded in `docs/UNVERIFIED.md`.

## Findings that were not taken as written

| Finding | Why |
|---|---|
| `AUTOMATIC_RETRY` must hold the pull request | The danger was an item that waits in review after the mark. No such state is left: a repair writes `REVIEW_FIX_REQUESTED`, which holds, and the other two end at a gate in the same transaction |
| "Review passed" must compare the run token or the time of the post | `reviewId` on the execution says the same, exactly, and is stored already |
| At review, "review passed" must accept only `clean`, `unstable` and `has_hooks` | Taken for land only. After a review the ordinary flow opens the gate also when the forge says `blocked`, and an approval then resolves the threads that block (artyomsv/code-spire#655). `dirty`, a draft and an unknown state are refused |
| State the time window of a conflict in the table | The window is gone. The try no longer depends on what the review waits for |
| A hold row tells the system's cancel from a person's | The outbox writes one for every run of the item. `run_cancel` and `work_ready_at` decide |

## Decided

1. **A new land gate by itself can expire**, and the item then stops, as every other item at land does. It saves the person the step Retry land.
2. **Item 641 needs no Recheck.** The unchanged branch proves enough (see "Whose stop it was").
3. **`review_fix_findings_left` with a new conflict stays with a person.** The merge would be a paid build that does not answer the finding.

# Repairs have a count of their own

Status: designed 2026-12-26. artyomsv/code-spire#767, part 3 of 3 after artyomsv/code-spire#755 (Raise limits) and artyomsv/code-spire#754 (automatic try). Amends ADR-045.

## Intent

The steps of a plan and the repairs of its pull request count on one limit, `maxRunsPerItem`. Seen in production: 9 steps and 6 repairs used 15 of 15 builds, and the next repair could not start. A long plan leaves less room for repairs, although it needs more of them.

The operator chose a fixed number: **15 repairs for each item, separate from the plan.** It is simple, and a loop always ends. When 15 are not enough, Raise limits gives more to one item.

### Rules

- A **repair** is a build that keeps the pull request it changes: a review fix (findings, checks or a conflict), a land fix, and each Retry build inside one. The entry modes `REVIEW_FIX` and `LAND_FIX` are exactly these.
- A repair adds 1 to `repairs` and nothing to `runs`. Every other build adds 1 to `runs` and nothing to `repairs`.
- A repair may start while `repairs < 15 + granted repairs`, and `maxRunsPerItem` is not 0. **0 still stops every build**: an operator uses it as the brake.
- Time, cost and calls stay one limit for the plan and the repairs. The step limit still does not count for a repair.
- `repairs` survives a readmission and a resume, as `runs` does. So the total for an item is bounded, whatever a person or the factory starts again.
- A `/fix` is no work-item build and does not count here. It has its own caps.
- The land setting "fix attempts" stays a second, smaller limit for land fixes.

### Non-goals

- A setting for the number. A profile does not carry it, so no profile, ceiling or admission needs a new version.
- To count the repairs of the past again.

## Approaches

| Approach | Trade-off |
|---|---|
| **A second counter in `WorkProgress` and a fixed number in the code (chosen)** | No migration and no new setting. Every reader of a repair's limit asks one method |
| A seventh number in `WorkPolicyLimits` | Each stored profile, ceiling and admission lacks it, and an absent number reads as 0, which stops all repairs. The operator asked for a fixed number |
| Count the repairs from the history | Three readers have only the item, not its history, and a readmission would need the older generations |
| No number: go on while each repair makes things better | "Better" is hard to measure, and a bad loop can use much of a subscription. The operator did not choose it |

## State

- `WorkProgress` gets a last component `long repairs`. `startKeepingExecution(.., "build", ..)` adds to it. All copies carry it, also the one that Resume builds in `WorkItemTransitions`.
- `WorkProgress.REPAIRS_PER_ITEM = 15`.
- `WorkLimitRaise` gets a last component `long extraRepairs`, the total of all grants of repairs, which is state as `extraRuns` is. `WorkLimitRaise.Numbers` gets a last component `long maxRepairsPerItem`.
- `WorkItemEvent.maxRepairs()` is `REPAIRS_PER_ITEM + extraRepairs`, stopped at the largest number.
- `WorkItemEvent.repairsLeft()` is the number that the Land step shows: `maxRepairs()` less the used ones, and 0 when `maxRunsPerItem` is 0.
- `WorkItemEvent.repairLimitReached()` is the one answer to "may a repair start", under the item's own policy and grants, in this order: `usage_unknown`, `maxRunsPerItem` when that limit is 0, `maxRepairsPerItem`, then time, cost and calls. It replaces `limitReachedKeepingExecution` and `withinKeepingExecution`, which are gone. To ask under other numbers, put them on the item first: a Recheck asks the item under the policy of now, and a raise asks its own `LIMITS_RAISED` event.
- `WorkItemLifecycle.enter` asks the repair limit for the build phase of a fix only. The phases of a fix after its build (verify, deliver, review) ask unknown usage, time, cost and calls, as today. So the 15th repair can still be verified and delivered.

## Raise limits

- A stop that a repair follows is a **repair stop**: every kind of `WorkLimitStop` but a phase's own, and a phase's own while a review fix holds the pull request. There the granted builds are repairs; at any other stop they are builds of the plan. `stop.beforeRepair(history)` answers this, and the static `WorkLimitStop.reached(item, isRepair)` names the limit that still refuses the item. It replaces `reachedWith`.
- `GET` gets `repairs: true` for a repair stop, `extraRepairs`, `used.repairs`, and `maxRepairsPerItem` in `now` and `adopted`.
- `POST` gets `extraRepairs`, 0 to 50, absent is 0. "N more" are N free repairs, as for builds. Repairs granted at a stop of the plan, or builds at a repair stop, would free nothing: 400 when the wrong one is sent is not needed, the answer is `limit_still_reached` or a grant that waits.
- The panel shows one number field. Its label is "More repairs for this item only" at a repair stop, else "More builds for this item only". The table gets the row "Repairs per item".
- The panel names every limit that is used up for the build that comes next, also the second one.

## What a person sees

- The policy card: "Runs per item" becomes "Builds of the plan", and a row "Repairs per item" shows used and allowed.
- The field of `maxRunsPerItem` in the profile editor becomes "Maximum builds of the plan". Its text says that repairs do not count, and that 0 stops all.
- A verify result gate says which count a retry uses.

## Compatibility

- **Older events** have no `repairs`: it reads as 0. So an item that is under way at the update keeps the builds it used, and gets 15 repairs in addition. An item that waits at `review_fix_item_limit_reached`, `review_fix_conflict_limit_reached` or `land_item_limit_reached` goes on when a person confirms Raise limits ("The limits already allow this item to go on"), or with Recheck or Retry land. An item at `review_fix_stopped` or `land_fix_stopped` is at no limit any more, so only Recheck or Retry land is offered. Nothing continues any of them by itself. An item whose limit was used up only by its earlier repairs is at no limit after the update. So when it waits for another reason, for example `review_fix_checks_left`, the watch may start its one repair when the pull request gets a new conflict, as for every such item.
- **A rolling deploy or a rollback:** an older orchestrator drops `repairs` and `extraRepairs` from the next event it writes, and counts a repair as a build again. Stop every old orchestrator first. After a rollback an item can stop earlier than expected; nothing runs without a limit.
- No migration, and no change for the workers.
- **An open browser tab** from before the update does not send the repairs, and its raise is refused `limits_changed`. A reload helps.

## Tests

| Test | Asserts |
|---|---|
| `WorkProgressTest` | A repair adds to `repairs` only, a build of the plan to `runs` only; every copy keeps both |
| `WorkItemEventTest` | 15 of 15 repairs name `maxRepairsPerItem`; a grant of 5 frees it; `maxRunsPerItem` 0 stops a repair; used-up builds do not; an older event reads as 0; readmission keeps the count |
| `WorkItemLifecycleTest` | A review fix and a land fix enter build with no builds of the plan left; the 16th is `policy_cap_reached`; a fix at verify does not ask the count |
| `WorkLimitStopTest` | A repair stop names `maxRepairsPerItem`, a stop of the plan `maxRunsPerItem` |
| `WorkReviewFixIT` | A plan that used all builds still gets its repair; the 16th hands over `review_fix_item_limit_reached`, note `maxRepairsPerItem` |
| `WorkLimitRaiseReviewIT` | +5 repairs on a repair stop: the review goes on and a repair is dispatched; the builds of the plan did not change |
| `WorkLandFixIT` | A land fix with no builds of the plan left; the view shows the repairs left |
| Dashboard | The field, the row, the labels and the second used-up limit |

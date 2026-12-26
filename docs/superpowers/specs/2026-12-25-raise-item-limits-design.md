# Raise the limits of a stopped work item

Status: designed 2026-12-25; built, not live-proven (docs/UNVERIFIED.md, "Raise the limits of a stopped work item"). artyomsv/code-spire#755, part 1 of 3. Amends ADR-045, ADR-033 and ADR-052.

## Intent

An item that used up a limit of its policy has no way on today. Admission pins the limits, so a higher limit in the profile
changes nothing, and the screen text "Raise it and recheck" is wrong. Seen in production: 9 plan steps and 6 repairs used 15 of 15 runs, the pull request is open, and a repair of failed checks cannot start.

An admin gets one action, **Raise limits**, that records a decision and continues the item. It does one or both of these:

- **R1, adopt:** the item takes the current limits of its profile and the repository ceiling.
- **R2, more builds:** this one item gets N more builds, also above the profile and the ceiling. The profile does not change.

The rules:

- Only the six numbers change: approval lifetime, runs, steps, wall time, cost, calls. Phase modes, gates and protected paths stay.
- The generation, the branch, the pull request and the completed plan steps stay.
- A raise of a profile alone still changes no admitted item.
- The decision is a durable event: who, note, old numbers, new numbers. Admin only.

### Non-goals

- Automatic retry (artyomsv/code-spire#754), and a separate budget for repairs (part 3).
- More wall time, cost or calls for one item: raise the profile and adopt. A ticket command: the dashboard and the API only.
- An item at an open gate. At a verify gate, Retry build first: at the limit it stops the item, and Raise limits is then offered.
  A protected-path refusal with no builds left has no Retry and no Raise limits: only "Deliver accepted steps" or Stop, and after Stop only Readmit. This gap stays, and is a row in `docs/UNVERIFIED.md`. A follow-up can use the existing `REBOUND` path of `WorkRefusalAnswers`.
- A build refused with `policy_changed_before_dispatch` outside a review or land fix: it did not stop at a limit. Readmit, as today.
- Unknown usage (`run_usage_unknown`), deployment caps, the land fix attempts of a repository, and the three draft revisions.

## Approaches

| Approach | Trade-off |
|---|---|
| **A grant beside the pinned limits, added after the meet (chosen)** | One new event component. All readers of `policy().limits()` see one number. A later lower ceiling still brakes the item |
| Write the higher numbers into `admittedLimits` | Not enough for R2: `select` still takes the minimum with the profile and the ceiling |
| Skip the profile and the ceiling for a granted item | A ceiling lowered later would not stop the item. It breaks the M3 rule "lowering the ceiling stops an item in flight" |
| Readmit | It replaces the modes, starts the plan again at step 1, and is refused while the pull request is open |
| A table of grants | The event history is the only writer of item facts (ADR-010). A second source could disagree with it |

## State and event model

### `WorkLimitRaise` (new record in `spire-contract`), a nullable component `raise` of `WorkItemEvent`

```java
public record WorkLimitRaise(long extraRuns, boolean adopted, Numbers from, Numbers to, String operator, String note, List<ProfileRef> profiles) {
    public record ProfileRef(String name, long version) {}
    /** The six numeric limits, without the protected paths. Each is at most 2^53 - 1. */
    public record Numbers(long gateTtlSeconds, long maxRunsPerItem, long maxStepsPerPlan, long maxWallClockSeconds, long maxCostMillicents, long maxCallsPerItem) {}
}
```

- `extraRuns` is the **total** of all grants of the item. It is state: every later event carries it.
- `adopted`, `from`, `to`, `operator`, `note` and `profiles` describe the latest raise. The history reads them from the event `LIMITS_RAISED` only.
- `profiles` are all profiles that took part, not only the selected one: another label can have the lowest limit. An event without them reads as an empty list.
- `Numbers.of` stops each number at 9007199254740991 (2^53 - 1), because a browser cannot read a larger JSON number exactly. The preview, the comparison and the event all go through it, so both sides agree. The effective limits do not change.
- They are not in `WorkControl`. The next build clears that slot, and PR artyomsv/code-spire#720 changes the record.

**Adopt** pins, for each of the six numbers, the larger of the old pin and `current`, the meet of the eligible profiles and the ceiling
now. `select` still takes the minimum with `current`, so the item gets exactly the current numbers, and a ceiling that is low only for a while never lowers the pin.
The pinned `protectedPaths`, modes and `admittedProfile` stay as they are. Current protected paths apply through the meet, as today.

### How `select` computes the effective limits

`base = meet(eligible profiles, ceiling, admittedLimits)`, as today. The effective runs are `base.runs + extraRuns`, or 0 when `base.runs` is 0. All other numbers are `base`.

- `WorkPolicy.select(labels, Rules, Admission)` is the full form: `Rules` are the allowed actors, the mappings and the ceiling, and `Admission` the admitted modes, the admitted limits and `extraRuns`. The two shorter forms call it. `WorkItemTransitions.select` stays the only caller, so the exact comparisons in the build, delivery, land and check repair paths see the same value on both sides.
- `WorkPolicy.Selection` gets `long extraRuns`: the grant that is inside its `limits`. `baseLimits()` takes it out again. A sum that does not fit stops at the largest number, and only the part that fits is stored as the grant, so `baseLimits()` stays exact. The 7-argument constructor stays, with 0, because eleven test files use it.
- `policy_clamped` is decided on `base`. A grant alone never marks an item as restricted.

| Later event | Result |
|---|---|
| The ceiling or profile is lowered | `base` falls, the grant stays on top. 15 + 5 becomes 10 + 5: with 17 used, the next build is refused. 0 stops all |
| The profile is raised, no act | No change: `admittedLimits` still binds |
| Adopt after a grant | The new base plus the grant. The dialog shows the sum before the admin confirms |
| Readmit, Regenerate, Resume after a takeover | `admittedLimits` becomes `policy.baseLimits()`, and the grant is added once. Used runs survive a new generation, so the grant must too |

`WorkItemEvent.readmit()` does the readmit row by itself: it pins `policy.baseLimits()` and applies `policy.withExtraRuns(raise.extraRuns())`,
which gives the same result when the grant is already inside. `stepsFit` then reads the new limits. No change in its three callers.

### The size of a grant

"5 more builds" leaves 5 builds, also when a lowered ceiling put the limit below the used runs. With `E` the effective runs after a
possible adopt, the new maximum is `max(E, used) + N`, and the stored total grows by `N + max(0, used - E)`. A sum that does not fit stops at the largest number; it never throws.

One event with milestone `LIMITS_RAISED`. Phase, status, reason, gate and progress stay as they were. The events that continue the item
follow in the same transaction. A `POLICY_CLAMPED` event can precede it, as for every decision.

## Where it is offered, and what continues

`WorkLimitStop.of(history, checksRecheck)` in `spire-contract` is pure, and it is the one answer for the view and the command. It is empty when the
usage is unknown. Else it names the kind of stop, and the limit reached (null when the limits were raised back meanwhile).

| Kind | State | What the action continues |
|---|---|---|
| `PHASE` | `stopped / policy_cap_reached` at any phase | The same phase in the same generation, with `entryMode(history)`. A build of a plan starts the **next** step. A spec or plan waits for the draft sweep. A gate not yet answered opens |
| `REVIEW` | review, `review_fix_item_limit_reached` or `review_fix_conflict_limit_reached`; or `review_fix_stopped` after a **limit stop** (below) **and** a limit is reached | A new review attempt. The review sweep (5 s) reads the review again and starts the batch on the same head |
| `CHECKS` | An item for which `WorkReviewRecheck.retry` is true, **and** a limit is reached | The special Recheck of the checks that were left, with its proof |
| `LAND` | land, `land_item_limit_reached`; or `land_fix_stopped` after a **limit stop** **and** a limit is reached | A new land decision on the verified head, as Retry land. A person approves; land then starts the fix |

- **The limit that must be free.** `PHASE`: `limitReached(limits, phase)`. All others, and a `PHASE` stop while a review fix holds the pull request: `limitReachedKeepingExecution(limits)`, because a build comes next and the step limit does not count for it.
- **`PHASE` at review with an open pull request** is a dead end today for wall time, cost and calls: Recheck, Readmit and Stop all refuse. R1 opens it.
- **The production item** is a `REVIEW` stop. The review starts, the sweep finds the failed checks, `WorkReviewFixHeads.release` removes the limit row, and `start` finds 15 of 20 runs. No new code is needed after the review starts.
- **A limit stop** is the event directly before the latest hand-off of this generation, with status `stopped` and reason `policy_cap_reached` or `policy_changed_before_dispatch` (`WorkLimitStop.FIX_STOPS`). The second one is a result of R1: a profile save refuses the last allowed repair while it waits for a slot, and its run is already counted. A repair that a person cancelled has no such stop, so the action is not offered and its head stays used. A `POLICY_CLAMPED` between the stop and the hand-off is skipped.
- **The release uses the same set.** `WorkReviewFixHeads.release` also supersedes a handed row with reason `review_fix_stopped` and a note in `FIX_STOPS`. `decide` writes the stop's reason as that note. Without it the head counts as "already made" and no repair starts.
- **`CHECKS` must survive other events.** The profile save that R1 needs makes the next scan append `POLICY_OBSERVED`, and today that hides the "checks left" state. `WorkReviewRecheck` changes in two places:
  - `left` and `candidate` accept the milestones `REVIEW_FIX_HANDED`, `POLICY_OBSERVED`, `POLICY_CLAMPED` and `LIMITS_RAISED`. The reason and the status still decide.
  - A helper `handed(history)` drops the trailing `POLICY_OBSERVED`, `POLICY_CLAMPED` and `LIMITS_RAISED` events that keep the place: same generation, phase, status, reason, attempt, execution and preparation. `original` uses it first and after each step back.
  - `replace` works in two steps. First it skips only the `POLICY_CLAMPED` written with the start, and compares the correlation at **that** revision, because `authorize` counted the raise. Then it applies `handed` to find the hand-off.
- If the checks are green meanwhile, the review runs instead of a repair. So the answer says that the item continues, never that a build started.

### Keep the builds of an item that stopped at a limit

Today `stopped` sends `HoldWorkRun` for all builds of the item (ADR-052, step 6), because only a readmit could go on. That ends a build that waits for
verify or delivery, and it revokes its publication for good. Now such an item can go on, so:

- `WorkRunHoldOutbox.dropsItsBuilds` is false for `stopped / policy_cap_reached`. The build waits and holds its disk.
- **The wait has an end.** A verify gate expires; a limit stop has no gate. So the new sweep `WorkLimitStopExpiry` writes the hold rows when the item's own approval lifetime (`gateTtlSeconds` of the stop event) has passed since the stop. It appends no event. The time runs from the latest event with status `stopped`, reason `policy_cap_reached` and milestone `WORK_ITEM_REFUSED`, so a later policy save does not extend it.
- `dropsItsBuilds` is true for milestone `READMITTED`: a new generation reads no older build, and nothing else would release them.
- **The deadline itself counts.** The sweep runs once a minute, so `GET`, and `POST` under the item lock, compare the time beside the hold row (`WorkLimitStopBuilds`). From that time on the action is refused `limit_build_ended` at `verify` and `deliver`.
- **After the hold**, and for items that stopped before the update: at `build` the next step can still start from the kept checkpoint (`SPIRE_RUN_HELD_RETENTION`, 7 days), while its build store is there. After that the step fails into the verify gate, as a lost checkpoint does today, and no completed step is rebuilt. At `verify` and `deliver` the action is refused `limit_build_ended`; Readmit is the way on.
- **Build stores.** `BuildStoreUse.NEEDS_IT` must count a build of a `stopped / policy_cap_reached` item while the build has no hold row. Today every stopped item counts as ended, so an operator could delete the store that holds the finished steps.
- **A store after the hold.** The run worker removes a held build and reports nothing. The retention is a setting of the run worker only, and 0 means never. So the orchestrator has no recorded fact and no safe time for "this checkpoint can still be used", and the store may be deleted after the hold. When the item is at `build`, its next step must start from a checkpoint, and the store of that checkpoint was deleted, the action is refused `limit_build_ended` before anything is recorded. The row of the store is locked (`FOR SHARE`) until the raise ends, so a delete in the same moment waits and then sees an item that needs the store.

## API

New class `WorkLimitRaiseResource`, path `/api/work-items/{id}/limit-raise`, both methods `@RolesAllowed("spire-admin")`.

**`GET`** reads the ticket's labels once and decides nothing. It answers 200:

```json
{ "revision": 141, "phase": "review", "limit": "maxRunsPerItem", "extraRuns": 0, "stepsLeft": 0,
  "profiles": [{ "name": "large", "version": 4 }], "ceiling": { "name": "team", "version": 2 }, "admitted": { "name": "small", "version": 3 },
  "used":    { "runs": 15, "steps": 9, "wallSeconds": 0, "costMillicents": 0, "calls": 0 },
  "now":     { "gateTtlSeconds": 86400, "maxRunsPerItem": 15, "...": 0 },
  "adopted": { "gateTtlSeconds": 86400, "maxRunsPerItem": 15, "...": 0 } }
```

`now` is what applies under the current policy without the act. `adopted` is what R1 would give, earlier grants included.
`profiles` are all profiles that the ticket's labels select **now**; a label changed after admission can select another one than `admitted`.
`stepsLeft` is, for `PHASE` with an unfinished plan, `total - index`, less one at `verify`; else 0.

**`POST`** `{ "expectedRevision": 141, "adoptLimits": false, "extraRuns": 5, "note": "...", "newLimits": { six numbers } }`

`newLimits` is what the admin saw and confirmed. The server computes the numbers itself under the lock and compares. This covers a changed
profile, ceiling, mapping or label between the dialog and the click, which the item revision does not.

| Status | `reason` | When |
|---|---|---|
| 200 | the item's new reason | Recorded and continued |
| 400 / 403 / 404 | none | 403: not an admin, or no verified operator. 404: no such item. 400: no revision, no or blank note, note over 1000 characters, `extraRuns` outside 0 to 50, neither part chosen, no `newLimits` |
| 409 | `work_item_changed` | Another revision; the second click of a double click |
| 409 | `limit_raise_unavailable` | The item is not stopped at a limit (also for `GET`) |
| 409 | `limit_still_reached`, `detail` names the limit | The new numbers do not free the item: for example +5 builds while the cost is used up, or a maximum of 0 |
| 409 | `limits_changed` | The computed numbers are not `newLimits` |
| 409 | `limit_build_ended`; `no_eligible_label` or `ceiling_missing` | `verify` or `deliver`, and the build was already ended or its time has passed; `build`, and the store of the checkpoint that the next step needs was deleted; no policy selects the item now (all also for `GET`) |
| 409 | `review_fix_not_auto`, `review_fix_already_made` | From the Recheck of `CHECKS` |
| 409 | the new reason, for example `deliver_off` | The continuation would leave the item `stopped`, `failed` or `not_eligible` again |
| 409 / 503 | `land_head_moved`, `retry_land_unavailable` / `retry_land_head_unavailable` | From Retry land; `retry_land_unavailable` also when a person closed or merged the pull request |
| 503 | `authority_changed_during_read`, `artifacts_changed_during_read`, or the read failure | The tracker or an artifact could not be read, or changed meanwhile |

A refusal records nothing. After the first append a refusal is thrown and caught outside the transaction, so the database rolls it back.

The item view gets `limitStop: { "limit": "maxRunsPerItem" | null, "buildKeptUntil": instant | null } | null`; the time is set only for a `PHASE` stop at `verify` or `deliver`. A history milestone gets `raise` (from, to, adopted, total extra builds, `profiles` as a list of names and versions, and the ceiling), and its operator and note for `LIMITS_RAISED`; `operatorSubjects` includes that operator.

## The command, step by step

`WorkLimitRaises` (new), in the lock order of Retry land:

1. Before any lock: observe the source, policy, labels and artifacts. For `LAND`, read the pull request: closed or merged is refused here, else keep its head. Then a new transaction: `transitions.current`, item lock, history, revision, preparation.
2. `WorkLimitStop.of`; then `WorkLimitStopBuilds`: for `verify` and `deliver` the deadline and the hold row of the build, for `build` the store of the checkpoint.
3. Build the raised item, select through `transitions.select`, check the free limit, then compare `newLimits`.
4. Append `LIMITS_RAISED` with cause `raise-limits:<uuid>`. Read the history again.
5. Continue: `enterPrepared` and `decide` (`PHASE`, `REVIEW`), the shared part of `WorkReviewRecheck.resume` (`CHECKS`), or the shared `WorkLandRetry.opened` (`LAND`), which writes **this** operator, note and head into `WorkControl` before `retryLandGate`. Else `LAND_RETRY_REQUESTED` would name the operator of an earlier Retry land.

**Concurrency.** The item lock and `expectedRevision` give one winner. The second click gets 409 and grants nothing. When a screen reads the item
again between two clicks, the item is no longer stopped at a limit, so the action is refused too. The build itself is started once by the paths that exist.

## Screen

- `RaiseLimits.tsx` (new) is rendered beside `WorkItemActions` in `WorkItemDetail.tsx`, for an admin, when `limitStop` is set. It is not keyed by the revision, so a live update does not close it. PR artyomsv/code-spire#720 does not change `WorkItemDetail.tsx`.
- The button **Raise limits** opens a `SidePanel` with the same title. The panel reads `GET` through React Query, with a key outside `workKeys.all`, so no notice spends a forge request.

| Element | Text |
|---|---|
| Subtitle | "This item stopped: runs per item, 15 of 15 used." |
| Check box, when `adopted` differs from `now` | "Use the limits of profile large v4 and ceiling team v2. This item was admitted with small v3." With several profiles: "the lowest limits of profiles a v1 and b v2". The second sentence only when the profile or version differs |
| Nothing blocks now (`limit` null) | "The limits already allow this item to go on." No check box; the request sends `adoptLimits: true` |
| `buildKeptUntil` | "The finished build is kept until 14:20 on 26 Dec. After that only Readmit can go on." |
| Number field, 0 to 50 | "More builds for this item only". Starts at the larger of 5 and `stepsLeft` when runs are the reached limit, else 0. With `stepsLeft` above 0: "The plan has 7 steps left; each needs at least one build." Fewer free builds than that show a warning, not a refusal. Hint: "The profile does not change. This may go over the profile and the ceiling." |
| Table | Limit, Used, Now, After. A changed row is marked. Cost through `formatExactCost`, with all five digits, because the admin confirms the exact number |
| Nothing to adopt, or still blocked | "The current profile and ceiling would not change the limits of this item. A profile, the ceiling or the limits at admission can hold a limit. Save a new version of each profile and ceiling that is too low, select it in the repository's Factory tab, then open this panel again." / "Cost is also used up. A profile, the ceiling or the limits at admission can hold it. Raise it in each profile and ceiling that is too low first." with the button off |
| Note and buttons | Required: "Why this item may go on; recorded with the item." Then "Raise limits and continue", "Cancel" |
| Success | Review: "Limits raised. The review is read again, and a repair starts if it is still needed." Land: "Limits raised. Land waits for your decision." Else: "Limits raised. The item goes on." |
| `limits_changed`, `work_item_changed` | "The numbers changed. Check them again." The panel reads `GET` again and keeps the note |

History line: "Limits raised by Ada: runs per item 15 to 20. Note." With adopt it also names every profile that took part, and the ceiling. The texts in `reviewFixReasons.ts` (two), and for `land_item_limit_reached`
and `policy_cap_reached`, name the action "Raise limits" and no longer say that a higher limit and a Recheck are enough.

## Compatibility

- **Stored events.** A missing `raise` reads as null, and a missing `Selection.extraRuns` as 0. No migration: the grant is in the encrypted event. This also avoids the migration numbers that PR artyomsv/code-spire#720 uses.
- **Every rebuild site must carry `raise`:** the seven copies in `WorkItemEvent`, and the rebuild in `WorkItemLifecycle.reconcile`. The shorter constructors still compile without it, so a test holds each one.
- **Rolling deploy and rollback.** An older orchestrator ignores both fields, and its next event loses the grant for good. The item then stops again at the old limit. The upgrade note says: raise limits only when every orchestrator runs the new version. No wire change for the workers.

## Documents

**ADR-045, amended 2026-12-25 (artyomsv/code-spire#755):** "An admin may raise the numeric limits of an item that stopped at one, without a readmission. The act adopts the current numbers of the profiles and the ceiling, or grants builds to this item only, or both. A grant is added after the meet, so it may exceed every label and the ceiling for `maxRunsPerItem`; a ceiling lowered later still lowers the sum, and 0 still stops. The pin never falls. Modes, gates and pinned protected paths stay as admitted. The act is a durable event with the operator, the note and both sets of numbers. Raising a profile alone still widens nothing."

- `docs/DECISIONS.md`: ADR-033 (the last clause on re-admission) and ADR-043 (numbers are excepted, modes are not) point to it. ADR-052, "When an item is over": a stop at a limit keeps its builds for the item's approval lifetime, a readmit ends them.
- `docs/factory/PRD.md` FR-F30; `docs/factory/AUTONOMY.md` rule 4 and the review fix loop; `docs/factory/PREPARED-TASKS.md`; `docs/SECURITY.md`, "M3 workflow authority"; `deploy/README.md`, "A build that waits or failed keeps its claim".
- `docs/CONTRACT.md`: a section "Raise limits" of its own, and one line in the policy paragraph. `docs/DATA-MODEL.md`: the component.
- `docs/HISTORY.md` with the upgrade note; `docs/UNVERIFIED.md` until a live proof; `CLAUDE.md` status; one fragment in `changelog.d/`.

## Implementation plan

Paths: `C` = `spire-contract/src/main/java/dev/codespire/contract/work`, `O` = `spire-orchestrator/src/main/java/dev/codespire/orchestrator/work`, `U` = `spire-ui/src/components/work-items`; tests in the matching `test` tree. No local builds: CI runs the tests. Order: 1, 2, then 3 to 5, 6, 7, 8.
Overlap with PR artyomsv/code-spire#720: one line in `WorkItemTransitions.select`, Retry land (now `WorkLandRetry`), the reason texts, `WorkRunHoldOutbox`, `WorkItemResource`, the golden file.

### Task 1: contract, the raise and the limits

- **Create `C/WorkLimitRaise.java`** as above, plus `Numbers.of(WorkPolicyLimits)` with the largest number. The constructor refuses `extraRuns < 0`.
- **`C/WorkPolicyLimits.java`:** `WorkPolicyLimits atLeast(WorkPolicyLimits other)`: the maximum of each number, with this record's own `protectedPaths`.
- **`C/WorkPolicy.java`:** `Selection` gets a last component `long extraRuns`; keep the 6- and 7-argument constructors (0). Methods `WorkPolicyLimits baseLimits()` and
  `Selection withExtraRuns(long total)` (the grant is 0 when `base.runs` is 0, else `min(total, Long.MAX_VALUE - base.runs)`; idempotent). Because `baseLimits` cannot read a removed grant, a base of 0 runs stores `extraRuns` 0.
  `select(List<CurrentLabel> current, Rules rules, Admission admission)`: decide `policy_clamped` on the base, then `withExtraRuns`. The 5- and 6-argument `select` call it with no grant.
- **`C/WorkItemEvent.java`:** last component `WorkLimitRaise raise`; keep the 21-argument constructor (null). All seven copies pass it. New `WorkItemEvent raised(WorkLimitRaise value, WorkPolicyLimits pinned)`
  (milestone `LIMITS_RAISED`, nothing else changes) and `long extraRuns()` (0 without a raise). `readmit()` pins `policy.baseLimits()`, and uses `policy.withExtraRuns(extraRuns())` both as the new policy and in `stepsFit`.
- **`C/WorkItemLifecycle.java`, `reconcile`:** the rebuilt event carries `previous.raise()`.
- `ContractSchemaSnapshotTest.NESTED` gets `WorkLimitRaise`, `WorkLimitRaise.ProfileRef` and `WorkLimitRaise.Numbers`; update `contract-schema.txt` by hand.

| Test | Asserts |
|---|---|
| `WorkPolicyBoundsTest.aGrantGoesOverTheProfileAndTheCeiling` | 15 + 5: `limits().maxRunsPerItem()` 20, `baseLimits()` 15, other numbers equal |
| `.aLowerCeilingStillLowersAGrantedItem`, `.aZeroMaximumStopsAGrantedItem` | ceiling 10: 15; ceiling 0: 0 |
| `.aGrantThatDoesNotFitStopsAtTheLargestNumber`, `.theLargestGrantOnTheLargestLimitDoesNotOverflow` | no exception, `baseLimits()` exact, the same grant twice changes nothing |
| `WorkLimitRaiseTest` | `Numbers.of` stops at 2^53 - 1 and changes no smaller number; a raise without `profiles` reads as an empty list |
| `WorkPolicyBoundsTest.aGrantAloneIsNotAClamp` | reason `policy_selected` |
| `.thePinTakesTheLargerNumberAndKeepsItsPaths` | `atLeast`: pin 15 and other 10 give 15; pin 15 and other 30 give 30; own paths only |
| `WorkItemEventTest.everyWitherCarriesTheRaise`, `.reconcileCarriesTheRaise` | each of the seven copies, and `reconcile` of an item that keeps no place |
| `.anOlderEventWithoutARaiseStillReplays` | JSON without both fields: `raise` null, `policy.extraRuns` 0 |
| `.readmissionKeepsTheGrantOnce` | `readmit()` twice: limit 20, pin 15 |

### Task 2: contract, `C/WorkLimitStop.java`

```java
public record WorkLimitStop(Kind kind, String limit) {
    public enum Kind { PHASE, REVIEW, CHECKS, LAND }
    public static final Set<String> FIX_STOPS = Set.of("policy_cap_reached", "policy_changed_before_dispatch");
    public static WorkLimitStop of(List<WorkItemEvent> history, boolean checksRecheck);   // null when none
    public String reachedWith(WorkItemEvent item, WorkPolicyLimits limits, boolean pullRequestHeld);     // null when free
}
```

`of` returns null on unknown usage or an open gate, then tests `CHECKS`, `REVIEW`, `LAND`, `PHASE`. The event before a hand-off: find the latest `REVIEW_FIX_HANDED` or `LAND_HANDED` of the generation, and read the one before it, `POLICY_CLAMPED` skipped.
`pullRequestHeld` is `WorkReviewFixLifecycle.holdsPullRequest(history)`.

`WorkLimitStopTest`: `aStoppedPhaseIsALimitStop`, `aHandedLimitIsAReviewStop` (both reasons), `aFixStoppedAtALimitIsAReviewStop` (both `FIX_STOPS`, also with `POLICY_OBSERVED` after the hand-off),
`aCancelledFixIsNoLimitStop`, `aStoppedFixWithFreeLimitsIsNoLimitStop`, `checksLeftNeedAReachedLimit`, `aLandLimitIsALandStop`, `aLandFixStoppedAtALimitIsALandStop`, `unknownUsageIsNoLimitStop`, `anOpenGateIsNoLimitStop`,
`aRaisedBackLimitIsNamedNull`, `aCheckOfTheReviewCountsTheNextBuild` (review, 15 of 15 runs: `maxRunsPerItem`), `theStepLimitDoesNotHoldAFix`.

### Task 3: orchestrator, the review paths

- **`O/WorkItemTransitions.java`:** `select` passes `item.admission()`, which has the admitted modes, the admitted limits and the grant; `Admission.NONE` without an item.
- **`O/WorkReviewFixHeads.release`:** a third statement supersedes rows with `state='handed' AND NOT superseded AND reason='review_fix_stopped' AND note = ANY(?)`, bound to `WorkLimitStop.FIX_STOPS`. An ordinary Recheck gets the same release; it cannot loop, because each round needs a person.
- **`O/WorkReviewRecheck.java`:** as in "`CHECKS` must survive other events". `static List<EventEnvelope> handed(List<EventEnvelope> history)`; `static boolean retry(List<EventEnvelope> history)`, called by `retry(item, store)`. All that reads the history is in `WorkReviewRecheckHistory`.
  Extract from `resume` everything after its three guards: `Outcome restart(Connection c, List<EventEnvelope> history, WorkItemTransitions.Observation observed)`.

| Test | Asserts |
|---|---|
| `WorkReviewRecheckRaiseIT.checksLeftSurviveAPolicySave` | `mixed` with runs free, save the same policy, reconcile the ticket: last milestone `POLICY_OBSERVED`; Recheck answers 200 and `dispatchedFix()` is a new run |
| `.checksLeftAreRepairedAfterAnAdoptedRaise` | `autonomous-two-runs`; map a profile with 5 runs; reconcile; POST adopt: 200, `observer.advance`, a new fix **is dispatched** on `HEAD`, runs 3 |
| `.checksLeftAreRepairedAfterMoreBuilds` | same without the save, `extraRuns` 1; and once more with a clamping ceiling, so `POLICY_CLAMPED` stands before the raise |
| `WorkReviewFixIT.aFixRefusedByAPolicySaveIsMadeAgain` | the last allowed fix waits, the policy is saved, `dispatcher.drain()`: `review_fix_stopped`, note `policy_changed_before_dispatch`; raise +1: a fix is dispatched, the old row is `superseded` |

### Task 4: orchestrator, the kept builds

- **`O/WorkRunHoldOutbox.dropsItsBuilds`:** the two rules above; rewrite the class comment.
- **Create `O/WorkLimitStopExpiry.java`:** `@Scheduled(every="${spire.work-limit-stop-interval:60s}", SKIP) void sweep()`. It selects up to 100 items `stopped / policy_cap_reached` that have a `work_run_effect` with `run_id` and `preparation_binding` and no hold row, oldest `updated_at` first.
  For each, `transitions.underLock`: load again, and when `!clock.now().isBefore(keptUntil(history))` call `holdRunsOf`. One failing item is logged and does not stop the others. `static Instant keptUntil(List<EventEnvelope> history)` (null when it is no such stop) is also used by the view.
  An item whose time has not come must not block newer ones: read on by `(updated_at, id)` until a page is short.
- **`orchestrator/buildstore/BuildStoreUse.java`:** `NEEDS_IT` as above, and its comment.

| Test | Asserts |
|---|---|
| `WorkItemOverIT.aStopAtALimitKeepsItsBuilds` | failed verify, runs used, Retry: `policy_cap_reached`, no hold row |
| `.aStopAtALimitEndsItsBuildsAfterTheApprovalLifetime` | clock +59 min: none; a `POLICY_OBSERVED` changes nothing; clock +61 min (`gateTtlSeconds` 3600): one row; a second sweep adds none |
| `.aReadmitEndsTheBuildsOfTheOlderGeneration` | a hold row for each run of generation 1 |
| `WorkBuildStoreUseIT.aStoreIsKeptForAnItemStoppedAtALimit` | delete refused; allowed after a hold row, and for `stopped / gate_rejected` |

### Task 5: orchestrator, the command

- **Create `O/WorkLandRetry.java`:** Retry land moves here from `WorkLandTransitions` as `controlled(request, observed, head)`. Its tail is `Outcome opened(Connection c, List<EventEnvelope> history, Retry retry)` with `record Retry(WorkItemEvent selected, WorkItemControl.LandRequest request, String head)`.
- **Create `O/WorkLimitStopBuilds.java`:** `static Instant keptUntil(stop, history)` for the view, and `boolean ended(Connection c, stop, history)` for `GET` and `POST`.
- **Create `O/WorkLimitRaises.java`** (`@ApplicationScoped`), with the steps of "The command":

```java
record Command(String id, long expectedRevision, boolean adoptLimits, long extraRuns, String note, WorkLimitRaise.Numbers newLimits, String subject) {}
WorkItemTransitions.Outcome raise(Command command);
record Used(long runs, long steps, long wallSeconds, long costMillicents, long calls) {}
record Preview(long revision, String phase, String limit, long extraRuns, int stepsLeft, List<ProfileRef> profiles, ProfileRef ceiling, ProfileRef admitted, Used used, WorkLimitRaise.Numbers now, WorkLimitRaise.Numbers adopted) {}
record Read(WorkItemTransitions.Outcome refused, Preview preview) {}
Read preview(String id);
```

  `current` is `transitions.select(observed, null).limits()`. The pin is `admittedLimits().atLeast(current)` with adopt, else unchanged. The effective number comes from `transitions.select(observed, raised)`.
  Refusal order: revision, preparation, `WorkLimitStop.of`, policy selection, `limit_build_ended`, `limit_still_reached`, `limits_changed`; for `LAND` also head and Land mode `approve`.
  After the first append, a refusal is `private static final class Refused extends RuntimeException` with the `Outcome`, caught outside `QuarkusTransaction.requiringNew()`. A 200 that leaves the item `stopped`, `failed` or `not_eligible` is thrown too, as 409. An observation or artifact failure is 503 before the append.
- **Create `O/WorkLimitRaiseResource.java`:** `GET` and `POST`, `spire-admin`, subject from `OidcSubjects`; the 400 rules of the table. Add it to `RESOURCES` in `WorkItemChangeCoverageTest`.
- **`O/WorkItemMilestones.java`:** `raise` on the milestone, its operator and note, and `operatorSubjects`. **`O/WorkItemResource.java`:** `Milestone.raise`, `View.limitStop`. **`O/UnreadableWorkItem.java`:** null for it.
- **Test helper `LimitRaiseCalls`** (test tree): static `post(id, revision, Raise)` with `Raise.moreBuilds(n, numbers)` and `Raise.adoptedLimits(numbers)`, `preview(id)`, and `record MappedLabel(policies, repository, label)` with `limitedTo(limits)`.

| Test class | Tests and what they assert |
|---|---|
| `WorkLimitRaiseReviewIT extends WorkReviewChecksFixture` | `moreBuildsStartThePendingCheckRepairOnTheSameHead` (setup of `aSecondFailureAtTheLimitClosesTheCheckRoundWithoutAnotherRun`; +5: a third run on `FIXED`, same branch and pull request, limit 7, profile row unchanged); `aConflictRepairStarts`; `aFixStoppedByWallTimeIsMadeAgain`; `aCancelledFixIsNotOffered` (GET 409, `limitStop` null); `aReviewStoppedWithItsPullRequestOpenGoesOn`; `twoClicksGrantOnceAndStartOneBuild` (two threads: 200 and 409, one `LIMITS_RAISED`, one run); `aRaisedProfileAloneChangesNothing` |
| `WorkLimitRaiseStepsIT extends WorkLimitRaiseFixture` | `aPlanGoesOnAtTheNextStep` (setup of `aStepRunCountsTowardMaxRuns`; the new run starts from step 1's head, step 1 is not built again, generation unchanged, `stepsLeft` 1); `adoptedLimitsContinueTheItem`; `adoptNeverLowersThePin` (pin 5 runs, ceiling 3 while cost is adopted, ceiling back to 5: 5 again); `modesAndProtectedPathsStay` (`admittedModes`, `admittedProfile`, `admittedLimits().protectedPaths()` equal, although the new profile has other modes and paths); `aLimitThatIsStillReachedRecordsNothing`; `changedNumbersAreRefused`; `aRefusedContinuationRollsTheDecisionBack` (history size equal); `aViewerIsForbidden`; `aNoteIsRequired`; `thePreviewNamesTheProfilesAndTheCeiling`; `theHistoryNamesTheOperatorAndBothNumbers`; `theHistoryNamesEveryProfileThatTookPart` |
| `WorkLimitRaiseKeptBuildIT extends WorkLimitRaiseFixture` | `theParkedBuildIsDeliveredAtItsVerifiedHead` (deliver stop, adopt more time: one permit for the parked run at its verified head, no new build); `aBuildThatWasEndedCannotBeRaised` (deliver, hold row: `limit_build_ended`); `theDeadlineEndsTheBuildBeforeItsHoldIsWritten` (`GET` and `POST`, no hold row); `aPlanCannotGoOnWhenTheStoreOfItsCheckpointIsDeleted`; `aPlanGoesOnAfterTheHoldWhileTheStoreIsThere` |
| `WorkLimitRaiseLandIT extends WorkLandFixture` | `landOpensANewDecision` (setup of `anItemOutOfRunsIsHandedNotStoppedDeeper`); `eachLandEventNamesItsOwnOperator` (Retry land by A, then a raise by B: `LAND_RETRY_REQUESTED` and `LIMITS_RAISED` name B and B's note); `aMovedHeadRecordsNothing`; `aPullRequestThatIsNotOpenRecordsNothing` (closed, then merged) |

### Task 6: screen

- **Create `U/raiseLimitsApi.ts`:** `interface LimitNumbers`, `interface LimitRaisePreview`, `readLimitRaise(id)`, `raiseLimits(item, input)`, `limitRaiseKey(id) = ['work-limit-raise', id]`. A refusal is an `Error` with a `reason` field and the text of `workReason`.
- **Create `U/RaiseLimits.tsx`:** props `item`, `started`, `changed`, as `WorkItemActions` has. The panel reads with `staleTime: 0` and sends only numbers from a read made since it opened. A ref blocks a second submit. The state is in `useLimitRaise.ts`, the fields in `RaiseLimitsForm.tsx`, the numbers and texts in `raiseLimitsNumbers.ts` and `raiseLimitsText.ts`.
- **Change** `U/WorkItemDetail.tsx` (render it after `WorkItemActions`, key `item.id`; the history line), `U/workItemDetailTypes.ts` (`limitStop`, `WorkItemMilestone.raise`), `U/workJourney.ts` (export `LIMITS`), `U/reviewFixReasons.ts` (changed texts), `U/raiseLimitsReasons.ts` (new, one text for each new refusal; `U/workReasons.ts` includes it).
- **`U/RaiseLimits.test.tsx`:** `shows used, now and after before confirming`; `keeps the button off without a note`; `says which limit still blocks`; `tells two costs apart that differ by one millicent`; `starts at the steps left and warns below them`; `reads again after limits_changed and keeps the note`; `reads again after work_item_changed`; `sends one request for two clicks`; `shows no button to a viewer or without a limit stop`; `says until when the build is kept`. `raiseLimitsText.test.ts` checks the source names and the guidance, `raiseLimitsNumbers.test.ts` the largest number, `RaiseLimits.history.test.tsx` the history line.
- **`U/workReasons.test.ts`:** `names Raise limits for every limit reason`; `has a text for every refusal of the raise`.

### Task 7: guards

`WorkItemPolicyIT.profileEditCannotWidenAnAdmittedVersion`, `WorkReviewFixIT.anItemLimitEndsTheLoop`, `WorkReviewRecheckIT.exhaustedAllowancePreservesTheHandedRound` and `ambiguousOrPublishedBuildIsNeverReleased` must stay green unchanged.
Break each of these once and see exactly one test fail: the two steps in `replace`, the note filter in `release`, `atLeast`, the `newLimits` comparison, the hold bound, the store rule, and the operator in `WorkLandRetry.opened`.

### Task 8: documents

Every file of "Documents" above. `docs/UNVERIFIED.md` gets: no live proof, the protected-path gap, a hold that arrives while the step starts. `changelog.d/added-raise-item-limits.md`, headline "Raise the limits of a work item that stopped at one".
`docs/HISTORY.md`, Upgrading: update every orchestrator before the first raise; a build of an item stopped at a limit now keeps its disk for the approval lifetime.

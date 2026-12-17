# Round-aware re-review: a full review once, then the changes

Part of #391. Date: 2026-12-10. Status: design, not built.

> **Amended 2026-12-16:** the round limit now posts new Blockers, and new Majors on changed lines, and holds nothing.
> See [the round limit design](2026-12-16-round-limit-blockers-and-majors-design.md); it replaces the `LIMIT` parts of
> sections 2, 6 and 7 below.

> **Amended 2026-12-17:** the round limit is replaced by a repository's "Only Blockers block from round", and the Major
> threshold's default is 2. See [the severity ladder design](2026-12-17-severity-ladder-and-follow-up-issue-design.md).

Operator's direction (binding): **"The harness should do a full review on the initial step, and on follow-up
reviews check the diffs."** The operator also answered five questions on 2026-12-10; those answers are marked
**operator's decision** and listed at the end. Everything else is a call made to turn that into something
buildable; each one is marked **my call** and listed again at the end.

## Intent

Stop review loops. Today every re-review reads the whole pull request again and also reconciles the prior
findings. New findings per round fall fast, then stay at 1 to 4 and never reach zero, so a pull request is never
approved by running out of findings. Beaver, the local reviewer mole replaced, converges because it reviews only
what changed since its last review, switches to verify-only after two rounds, and remembers what was dismissed.

## What we know (evidence)

Measured 2026-12-10 on 13 pull requests reviewed by `code-spire-mole` between 2026-12-08 and 2026-12-10
(`collect.mjs`, one JSON per pull request; a round is one Approve or Request changes review by mole).

| Pull request | Rounds | State at collection | New threads: round 1 / 2 / 3 / 4+ | Major+ in 4+ |
|---|---|---|---|---|
| monorepo#1904 | 59 | changes requested | 12 / 7 / 6 / 158 | 155 |
| quil#298 | 30 | approved at round 30 | 12 / 3 / 4 / 55 | 41 |
| monorepo#1900 | 13 | changes requested | 10 / 1 / 0 / 18 | 0 |
| code-spire#528 | 12 | changes requested | 28 / 8 / 6 / 24 | 18 |
| marauder#271 | 12 | approved at round 12 | 13 / 4 / 1 / 23 | 19 |
| monorepo#1898 | 11 | approved at round 11 | 5 / 1 / 1 / 8 | 0 |
| monorepo#1903 | 9 | changes requested | 5 / 4 / 2 / 14 | 6 |
| code-spire#525 | 7 | approved at round 7 | 11 / 4 / 2 / 2 | 0 |
| code-spire#527 | 6 | changes requested | 8 / 3 / 3 / 5 | 3 |
| four others | 1 or 2 | approved | at most 2 in round 1 | 0 |

- **Every round was a new head** (rounds equal distinct heads on all 13). The loop is push, review, push.
- **Median rounds to approval** over the 8 approved pull requests: 4.5. Five were not approved after 6 to 59 rounds.
- **The Major-anywhere exception is the loop.** For seven looping pull requests, each thread opened in round 4 or
  later was checked against GitHub's compare of the previous reviewed head and that round's head (`delta.mjs`:
  is the thread's line an added line of that compare):

  | Round 4+ threads | On a line added since the previous reviewed head | Not | Unknown |
  |---|---|---|---|
  | Major and above (243) | 64 | 179 (74 %) | 0 |
  | Below Major (66) | 56 | 2 | 8 |

  The check is stricter than `NewFindingScope.inScope` (one line, added lines only), so "not" is slightly overstated.
- **Docs-only pull requests loop below Major.** monorepo#1900 and #1898 have no late Major finding: each fix adds
  lines, the new lines get a MINOR, and the repository blocks at Minor.
- **A withdrawn finding comes back.** On code-spire#525 and marauder#271 the reply run answered the author
  "I'm withdrawing this finding", and the next re-review answered the same thread "Still open". The reply's
  concession is prose; nothing stores it. Only 3 threads in the set carry an `acknowledged` verdict.
- **A thread widens.** On code-spire#528 one thread got three "Still open" replies, each naming a new edge case
  (`:0443`, an empty port) after the previous one was fixed.

What the code does today:

- `NewFindingScope` (review worker, both paths and the agent merge) drops a new finding below Major on a line not
  changed since the last reviewed head and lists it in the body (#527). Major and above is kept anywhere. An
  unreachable prior head bounds nothing.
- The API review call always reads the whole pull request diff; only the reconcile call reads the compare. The
  harness prompt always names `git diff $(git merge-base refs/spire-base/<target> HEAD) HEAD`.
- A closed verdict (`RESOLVED`, `ACKNOWLEDGED`, `SUPERSEDED`) leaves the open set, and nothing carries it to
  the next review, so a declined finding can be raised again as new.
- There is no round number a rule could read. `round` in the contract is the run number (the count of
  `ReviewRequested`), which also counts skipped, superseded and failed runs.

## Goals

1. Round 1 is a full review, as today.
2. Every later round reviews what changed since the last reviewed head, and verifies the open prior findings.
3. New code is always reviewed fully: every round posts findings of every severity on the changed lines. From a
   round threshold only Major and above block, and a hard limit ends new findings.
4. A finding a person declined, or the bot withdrew, is closed, stays closed and is never raised again.
5. The same rules on the API path, the harness path and the agent merge.
6. Proven on production data before and after.

## Non-goals

- Changing round 1, the lenses, the agents or the verify pass.
- Changing "Block approval at" in rounds before the threshold. From the threshold it is raised to Major when it
  is set lower (section 6).
- Learned preferences across pull requests (ADR-027). Declined memory here is per pull request.
- Tracking code across a rebase by content. It is the named mitigation if rebases turn out to matter (Risks).

## Constraints

- Domain events are appended only by the aggregate (ADR-010). Workers emit integration events.
- Finding text may quote source: Tink-encrypted at rest, never in the domain stream, never logged.
- Diffs are never persisted (ADR-011).
- Prior state is command-carried; the worker stays stateless across runs (ADR-019).
- A new component on a wire record gets a wither; `ContractSchemaSnapshotTest` changes on purpose.
- Replies and thread actions count only from people with push access (`ReplyTrust`); the bot is known by its
  stable id, never by name.
- Prefer a deterministic filter to a prompt rule. A prompt rule is a request; the 179 late Major findings above
  were all written under a prompt that already says "anchor each finding on a line the change adds or alters".

## The design

### 1. The round number

A **round** is one complete review posted on the pull request: not degraded, not partial, posted
(`ReviewCompleted`). The review being made is round `completed + 1`. **My call:** skipped (CI failed),
superseded, cancelled, failed, refused, degraded and partial runs do not count, so a pull request stays in round 1
until one complete full review is posted.

- Counted per pull request, across heads, by the orchestrator, from the review's own stream: the
  `ReviewCompleted` events after the last full-review request. No new table.
- The existing `round` (run number) keeps its name and meaning. The new number is `reviewRound` in code and
  "Round" in the posted body.
- A dashboard Re-run on any head is a round like any other and runs in the mode its number gives.
- **Resets to round 1 (my call):** a new dashboard action **Re-run as full review** (`RequestReview` with trigger
  `rerun_full`), and a change of the pull request's target branch. A reset keeps the open findings (they are
  reconciled) and the declined findings.
- A force push or rebase does **not** reset the number (section 3).

### 2. Modes

The orchestrator picks the mode from the round and two numbers, and carries it on the command. The worker
enforces it after parsing.

| Mode | Rounds | The model reads | A new finding is posted when | What blocks |
|---|---|---|---|---|
| `FULL` | 1 | the whole change | always (today's behaviour) | "Block approval at" |
| `DELTA` | 2 to N-1 | the delta | it is on a delta line (any severity), or Major and above anywhere (today's rule) | "Block approval at" |
| `MAJOR_BLOCKS` | N to L-1 | the delta | it is on a delta line (any severity) | Major and above only |
| `LIMIT` | L and later | the delta | never | Major and above only |

- **New code is always reviewed fully (operator's decision).** In every round before the limit, a finding of any
  severity on a delta line is posted as an inline comment. No round rule lowers what is reported on new lines.
- **From round N only Major and above block (operator's decision).** A Minor finding is still posted, and its
  thread is still verified in later rounds, but it does not count toward the verdict. Section 6 has the rule.
- **N, "Only Major and above block from round":** a repository setting, default **3**, values 2 to 6 and Never.
  The default applies to every repository on upgrade (operator's decision: the loops must stop). Never keeps
  `DELTA` for every later round.
- **Off the delta from round N (my call):** a Major finding on a line that did not change since the last reviewed
  head is listed and not posted, as findings below Major already are today. This is the 74 % in the evidence; a
  Major-anywhere rule in late rounds would keep the loop the threshold is meant to end. `DELTA` rounds keep
  today's Major-anywhere rule, so round 2 still catches what round 1 missed.
- A BLOCKER is posted in every mode, anywhere (**my call**: a crash, data loss or security hole is never hidden
  by a round rule).
- **L, the round limit:** one app setting `review.round-limit`, default **8**, not per repository (**my call**).
  Without it nothing guarantees an end: monorepo#1904 had 33 late Major findings on freshly changed lines, and
  those are still posted and still block.
- In every mode the open prior findings are verified. Verifying is never limited.
- A finding that is not posted is listed in the body (section 7), opens no thread and does not block.

What this does to the two loops in the evidence:

- **Code loops** (late Major findings): the 179 off the delta are listed, not posted. The 64 on changed lines
  are posted and block, as they should; the round limit bounds them.
- **Docs-only loops** (monorepo#1900, #1898): the Minor on each freshly added line is still posted, so the
  author sees it, but from round 3 it does not hold the pull request. Neither had a late Major, so each would be
  approved at the first round from 3 on with no Major open (the replay in section 9 gives the round).

### 3. The delta

The delta is **the lines changed between the last reviewed head and this head that are also changed lines of the
pull request's own diff at this head** (**my call**: the intersection). The second half removes lines that arrived
by merging the target branch, which GitHub's compare includes today (docs/UNVERIFIED.md, "The re-review scope
bound").

- The last reviewed head is `PriorRun.headCommit` (the last posted run), as today.
- Same head (a Re-run): the delta is empty. Prior findings are verified; no new finding is on a delta line.
- **The last head is unreachable, or is not an ancestor of this head** (force push, rebase): the delta is
  unknown. **My call:** the round reads the whole change, the round number does not reset, and no finding is
  dropped for its place (today's fail-open) in `DELTA` and `MAJOR_BLOCKS`; `LIMIT` posts nothing. What blocks
  still follows the mode, so a wide round after a rebase cannot hold a pull request on a Minor from round N.
  The body says the earlier head could not be compared.
- `InterHeadDiff` must learn whether the prior head is an ancestor. Today a compare that "works" for a rewritten
  history returns the diff from the old fork point, which reads as a delta and is not one.

### 4. What the model reads

- **API path.** In `DELTA` and later the review call's diff is the compare (cut to the pull request's files)
  instead of the whole diff. The prompt gains one paragraph: the change was reviewed before at `<head>`; this is
  what changed since; report only on these lines; read the rest of the file to judge them. The reconcile call
  is unchanged. Unknown delta: the whole diff, as today.
- **Harness path.** The preamble's "change under review" becomes `git diff <lastHead> HEAD`, limited to the files
  of the pull request's diff, with the same paragraph. The agent still has the whole checkout to read around the
  change. Unknown delta (`PreparedPrior.incremental` is false): today's merge-base command.
- **Agents.** A separate API agent gets its slice of the delta. The merge applies the filter once, as today.
- **No "late round" instruction.** The model is never told to report less on new lines: that would contradict
  "new code is always reviewed fully". From round N both paths add one severity sentence only (prompt only,
  **my call**): MAJOR is a bug or risk a user meets in ordinary use; a failure that needs an unlikely input is
  MINOR. Major is now the line that blocks, so its meaning has to hold.
- **Reconcile, both paths** (prompt only): judge each prior finding as it was written. When its stated failure
  scenario no longer happens it is resolved; a different scenario is a new finding, never a "still open".

Why the model input changes at all, when the filter would be enough: it is the operator's direction, it is what
beaver does, a delta round is cheaper on an API key, and a model that never reads the old lines writes nothing
the filter must then drop and list.

### 5. Declined findings

A finding is **declined** when one of three things happens. All three need a person with push access who is not
the reviewer bot (`ReplyTrust`'s rule, measured by the worker). **The pull request's author counts (operator's
decision):** any person with push access, the author included, may decline a finding up to Major, by a reply the
bot accepts or by resolving the thread. The accepted risk: an agent that posts as the operator's account can
close its own findings. The approval names every declined finding and the timeline keeps who declined it.

| Source | What happened | Detected by |
|---|---|---|
| `RECONCILE` | The author gave a reason in the thread and reconcile answered `acknowledged` | the model's verdict (exists today) |
| `REPLY` | The author replied and the reply run withdrew the finding | a new machine-read part of the reply answer: `decision` = `stands` or `withdrawn`. `FollowUpGenerated` carries it; the prose alone never counts |
| `THREAD_RESOLVED` | A person resolved the bot's thread on the forge | the worker's thread read, which gains `resolved` and `resolvedBy` (stable id). The finding gets an `ACKNOWLEDGED` verdict in code, is left out of the reconcile prompt, and gets no reply |

- **A BLOCKER cannot be declined** by any of the three (**my call**), and there is no dashboard decline of one
  for now (operator's decision). The reply prompt says so and the code ignores a decline of one; it needs a fix.
- **Stored (event-sourced).** The worker reports the decline on an integration event (a verdict, or the reply's
  decision). A saga sends `RecordFindingDeclined`; the aggregate appends
  `FindingDeclined{threadRef, path, line, severity, source, actorId, reviewRound}`. Coordinates and ids only: no
  message, no reason text, no email. The projection marks the `review_finding` row (`verdict = ACKNOWLEDGED`,
  new columns `declined_source`, `declined_by`), removes the finding from the open set at once, and writes a
  timeline line. The reason stays where it was written, in the forge thread.
- **Carried.** `PriorRun` gains `declined`: up to 50 declined findings (path, line, severity, message, threadRef,
  source). The message is decrypted for the command, as prior findings are today.
- **Never judged again.** A declined finding is not in the open set, so reconcile never sees it and no "still
  open" can follow a withdrawal. This is what fixes the flip on #525 and #271.
- **Never raised again.** The prompt lists them as "already decided, never report" (the existing already-reported
  section and `reported-findings.md`). After parsing, the worker drops a new finding that matches a declined one.
  **Matching (my call):** same file (renames followed), and either
  - *place*: the new finding's range is within 3 lines of the declined thread's current line, read from the
    forge (the thread is the finding's identity and the forge moves its line; an outdated thread has no place), or
  - *text*: the two messages share at least 60 % of their word set after normalising (lower case, no
    punctuation, no code spans).
  The dropped finding is counted in the body. A BLOCKER is never dropped by a match. The 3 lines and the 60 %
  are tuned on the collected data before slice 3 merges.
- A fixed (`RESOLVED`) finding is not in this list: the same defect coming back is a regression and is reported.

### 6. Verdict and "Block approval at"

- `ReviewVerdictDecision`'s rule stays: open findings at or above a level block. The level is the repository's
  "Block approval at" in rounds 1 to N-1. **From round N the level is "Block approval at", raised to Major when
  it is set to Minor** (operator's decision). A repository that blocks at Blocker keeps blocking at Blocker.
- **It applies to every open finding below Major, whichever round raised it (my call).** The alternative, only
  findings first raised in round N or later, needs a per-finding flag in the open set and lets one old Minor
  thread hold a pull request through any number of rounds. The cost of the simple rule: an author can leave a
  round-1 Minor open and be approved in round N with it still open and visible.
- The orchestrator computes the level from the round; `VerdictFacts.blockAt` receives it, and the timeline line
  names both ("open_at_or_above_major=0 · round 4, repository level minor").
- A declined finding is closed, so it does not count. **A pull request reaches Approve once only declined
  findings, and from round N open findings below Major, remain.** The body lists both, so the approval says
  what it rests on.
- A finding listed and not posted (off the delta, or at the limit) does not block, as today.
- `LIMIT` (operator's decision): if this round listed a new Major or above on a delta line and nothing tracked
  blocks, the review is a **Comment**, reason `round_limit`, and raises the attention row `REVIEW_ROUND_LIMIT`
  once per pull request: the bot stops, a person decides. With nothing listed it approves.
- A decline in a reply does not post a new verdict by itself (operator's decision). The next push or Re-run
  does. A Re-run on an unchanged head with nothing open makes **no model call** (**my call**): an empty result
  goes through the usual post step and carries the verdict.
- The factory land gate reads the same count at the same level, so a factory pull request lands in round N with
  an open Minor. The review page's "blocking" count uses the same level.
- The Verdict labels follow the posted verdict and need no change.

### 7. What the body tells the author

One line under the summary, on every round after the first:

- `DELTA`: "**Round 2.** Reviewed the changes since `abc1234`."
- `MAJOR_BLOCKS`: "**Round 4.** Reviewed the changes since `abc1234`. From round 3 only findings at Major and
  above block this pull request; 2 open findings below Major do not."
- `LIMIT`: "**Round 8, round limit.** No new findings are opened on this pull request. The items below need a
  person."
- Unknown delta: "The earlier head `abc1234` could not be compared, so this round read the whole change."

Then the existing #527 note, widened: "N new findings were not posted" with the reason, and the list (place,
severity, 200 characters, 10 then "and N more", the same size budget). Then:

- "**Declined (2):** `path:line` (Major), withdrawn after a reply by @handle; `path:line` (Minor), thread resolved
  by @handle." Handles are rendered from stable ids, as elsewhere.
- "N findings matched a declined finding and were not posted."

### 8. Where each rule lives

| Rule | Prompt | Worker filter (deterministic) | Orchestrator | Why |
|---|---|---|---|---|
| Round number, mode, N, L | | | decides, carries | it owns the stream and the settings |
| Delta as model input | yes (both paths) | | | the operator's direction; cost; less to drop |
| New finding on a delta line | says so | `NewFindingScope` enforces | | the prompt rule alone already failed 179 times |
| Every severity posted on delta lines | | keeps them | | the operator's decision; nothing to enforce but the absence of a drop |
| Major off the delta listed from round N | | `NewFindingScope` enforces | | the measured loop; a prompt cannot hold it |
| Only Major and above block from round N | one severity sentence | | raises the level for the verdict and the land gate | the verdict is the orchestrator's (ADR-047); the worker and the model never see it |
| BLOCKER always posted | | enforces | | a safety valve must not depend on the prompt |
| Thread resolved by a person | | writes the verdict | | a forge fact needs no model |
| Reply withdrawal | model fills `decision` | reads the field, checks trust and severity | records it | judging a reason needs a model; recording it does not |
| Declined never judged | | | leaves the open set | already how closed verdicts work |
| Declined never raised | lists them | match filter | carries the list | the prompt list alone is today's "already reported", which leaks |
| Judge a finding as written | yes | | | no deterministic test exists; measured instead (section 9) |
| Verdict, round limit hold | | | decides | ADR-047: the agent never gives a verdict |

### 9. Measurement

The two scripts move into the repository (`spire-review-eval/scripts/rounds/`, scripts only: the collected JSON
quotes private code and is not committed). `collect.mjs` learns the new body lines (round, mode, not posted,
declined).

**Before a slice merges (replay, no model).** Apply the slice's filter to the collected threads:

- Slice 1 at N = 3: of the 243 round-4+ Major threads above, at most 64 would be posted and block. The 56
  below-Major threads on changed lines would still be posted and would not block. Re-run with
  `NewFindingScope`'s real range rule and with round 3 included, and record the numbers in the PR. Also record,
  per pull request, the first round from 3 on with no open Major: the round it would have been approved in.
- Slice 3: how many later threads match an earlier closed thread at 3 lines and at 60 %, and a hand check of 20
  matches for wrong ones.

**After each slice is live** (two weeks, or 20 pull requests with a second round, whichever is later), against
the baseline above:

| Measure | Baseline | Target (**my call**) |
|---|---|---|
| Median rounds to approval | 4.5 | 3 or fewer |
| Pull requests that reached round 9 | 7 of 13 | none without a `REVIEW_ROUND_LIMIT` row |
| New blocking threads per round, round N and later | 1 to 4 | 0.5 or fewer on average |
| New non-blocking threads per round, round N and later | not split today | reported; if authors keep pushing for them, the loop moved rather than ended |
| Pull requests approved with an open finding below Major | 0 | reported, with the count of those findings |
| "Still open" after a withdrawal in the same thread | seen on 2 of 13 | 0 |
| Threads with 2 or more "Still open" replies | 9 threads on 6 pull requests | reported, no target yet |

**Missed real bugs.** Every finding listed and not posted is a candidate miss. Read 30 of them by hand, Major
first: was it real, and did the author fix it anyway? If more than 1 in 5 is a real bug a user would hit, raise N
or apply the mitigation in Risks before the next slice. The result goes into the acceptance record.

### 10. Risks

- **A real bug on an unchanged line, found late.** This is why Major-anywhere exists. Mitigations, in order:
  it is listed in the body, never silently dropped; a BLOCKER is always posted; round 1 and `DELTA` rounds still
  catch it; **Re-run as full review** is one click; the hand audit in section 9 decides whether N moves.
  Not taken: a full sweep before Approve (it restarts the loop it ends).
- **A fix that breaks an unchanged caller.** The finding belongs on the changed line that causes it. A model
  that anchors it on the caller loses it from round N. The prompt says where to anchor; the list shows the miss.
- **Severity drift.** Major is now the line that blocks from round N, and severity is model text. A model that
  calls an edge case Major keeps the loop; one that calls a real bug Minor lets it through. The severity
  sentence is the only control. Measured as the share of BLOCKER and MAJOR per round before and after.
- **Minor findings left open at approval.** From round N a pull request is approved with Minor threads open.
  The body counts them. A repository that wants every Minor fixed sets the threshold to Never.
- **The loop moves instead of ending.** Minor comments still arrive every round. An author, or an author agent,
  that fixes every comment keeps pushing. The bot no longer demands it; the measurement shows whether it happens.
- **A person closes a real finding.** Anyone with push access can decline up to Major by resolving a thread,
  the author included. The approval names it and the timeline keeps who. A BLOCKER cannot be declined.
- **Agents that author as the operator's account** can resolve threads and so close their own findings.
  Accepted by the operator (section 5).
- **A wrong match hides a new finding.** The drop is counted in the body; thresholds are tuned on data; a
  BLOCKER is exempt.
- **Rebases.** Each rebase gives one wide round (only Major and above block in it from round N). If the data shows this
  matters, keep a keyed hash of the reviewed added lines per file and take the delta from content. Not built.
- **The default changes every repository on upgrade** (operator's decision). Never restores today's blocking
  per repository; the upgrade note in HISTORY.md says so.

## Rollout

- **Migrations** (next free is V134): `repository.major_blocks_from_round INT NOT NULL DEFAULT 3` (0 is Never),
  checked to 0 or 2 to 6, so every existing repository gets 3; `review_finding.declined_source`, `review_finding.declined_by`. The app setting
  `review.round-limit` uses the existing settings table.
- **Wire.** New components, each with a wither and a snapshot change: the mode and round on `GenerateReview`,
  `PrepareHarnessReview`, `FinishHarnessReview` and `MergeFindings`; `PriorRun.declined`;
  `FollowUpGenerated.decision`; the thread read's `resolved` and `resolvedBy`. New domain event `FindingDeclined`
  and command `RecordFindingDeclined`. A command without a mode behaves as today.
- **Upgrade order:** the review worker before the orchestrator, so no worker receives a mode it cannot enforce.
- **Docs:** CONTRACT.md (event, command, decide table, the new components), DATA-MODEL.md (columns),
  SECURITY.md (who may decline, and that a BLOCKER cannot be), RUN-TOPOLOGY.md §6B (the harness prompt per mode),
  HISTORY.md per slice, the CLAUDE.md status snapshot rewritten.
- **ADRs:** amend ADR-019 (the review call reads the delta after round 1; modes; declined findings carried),
  ADR-047 (the blocking level is raised to Major from round N; declined findings do not block; the
  `round_limit` hold), ADR-050 (the harness diff command and prompt
  per mode). No new ADR (**my call**).
- **docs/UNVERIFIED.md**, one entry per slice until live-proven: the modes on each forge; a force push and a
  target-branch merge live; the ancestor check per forge; the reply `decision` on a harness and on the API; the
  `resolvedBy` read on GitLab and Bitbucket (may not exist: then `THREAD_RESOLVED` is GitHub only and says so);
  the match thresholds; the round limit. Amend the existing scope-bound entry.

## Slices (one pull request at a time)

1. **Rounds, modes, the blocking level and the off-delta filter.** The round number, the repository setting
   "Only Major and above block from round" and its screen, the mode on the commands, the level raised to Major
   from round N in the verdict, the land gate and the review page, `NewFindingScope` per mode (Major off the
   delta listed from round N), the delta intersection and the ancestor check, the BLOCKER valve, the body lines,
   the severity sentence. No change to what the model reads otherwise.
   *First because* it is deterministic, small, and removes both measured loops: the docs-only one by the level,
   the code one by the filter.
2. **The delta as model input** (the operator's direction in full). The API review call's diff, the harness diff
   command, the agents' slices, the reconcile "as written" sentence, prompt baselines and review-eval prompt files.
3. **Declined findings.** The event and command, the columns, the thread-resolved verdict, the reply `decision`,
   the carried list, the match filter, the body list, the no-call Re-run.
4. **The round limit and Re-run as full review.** The app setting, the `round_limit` hold, the attention row,
   the dashboard action, the target-branch reset.
5. **Acceptance.** The measurements of section 9 after each slice, in `docs/factory/`-style acceptance records.
   The tools are in `spire-review-eval/scripts/rounds/` (2026-12-12, before any slice had its two weeks live); the
   records follow once a slice has two weeks or 20 pull requests with a second round live, whichever is later.

Each slice: guards mutation-checked, CI only, live test on the dev stack before merge.

## Left to the builder

- Whether `ReviewCompleted` is appended for a degraded or partial review today; if so the count needs a marker.
- How each forge's compare reports ancestry (GitHub `status`; GitLab and Bitbucket to be read).
- The exact prompt wording, and where the mode paragraph sits in the locked and editable parts.
- Whether the reply `decision` rides a JSON answer or a last line the worker strips; the locked FOLLOWUP contract
  changes either way.
- In which aggregate states `RecordFindingDeclined` is accepted (a reply can arrive after `COMPLETED`).
- The settings screen wording.

## Calls made in this design (not the operator's words)

- What counts as a round, and that incomplete runs do not.
- Resets: Re-run as full review and a target-branch change only; a force push does not reset.
- Four modes; `DELTA` keeps today's Major-anywhere rule; BLOCKER is posted in every mode.
- From round N a Major off the delta is listed and not posted.
- From round N the raised level applies to every open finding below Major, whichever round raised it.
- The setting's values (2 to 6 and Never) and its column name. L is an app setting, default 8.
- One severity sentence from round N, and no other late-round instruction.
- The delta is the compare intersected with the pull request's own changed lines.
- Unknown delta: whole change for that round, nothing dropped for its place, number kept.
- A BLOCKER cannot be declined on the forge.
- `FindingDeclined` as a domain event with coordinates only.
- Matching by place (3 lines, from the forge thread) or text (60 %), same file.
- A same-head Re-run with nothing open makes no model call.
- The targets in section 9, and the 1-in-5 audit bar.
- Slice order: the filter before the model input.
- Amend ADR-019, ADR-047 and ADR-050 rather than write a new ADR.

## Decided by the operator (2026-12-10)

1. **Who may decline.** Any person with push access, the pull request's author included, may decline a finding
   up to Major by resolving its thread or by a reply the bot accepts. The risk that an agent posting as the
   operator's account closes its own findings is accepted.
2. **The threshold.** New code is always reviewed fully: every round posts findings of every severity on the
   changed lines. From round N only Major and above block; a Minor is still posted and does not hold the pull
   request. N is a repository setting, default 3, and the default applies to every repository on upgrade.
3. **The round limit.** A Comment plus an attention row.
4. **A decline in a reply** posts no verdict by itself; the next push or a Re-run does.
5. **A BLOCKER** cannot be declined from the dashboard for now.

No question is open.

## Corrections from building slice 1 (2026-12-10)

- **Upgrade order.** No roll order is needed: a command without `reviewRound` is reviewed as today, and a worker from
  before it ignores the unknown field.
- **The body line in slice 1.** The model still reads the whole change until slice 2, so slice 1 writes no
  "Reviewed the changes since…" line; it writes the round line only when the blocking level was raised.
- **`PrepareHarnessReview`** carries no round in slice 1 (the harness filter runs at finish); slice 2 adds it.
- **Degraded and partial reviews** count as rounds in slice 1; slice 4 decides with the reset.
- **The severity sentence** moved to slice 2, with the other model-input changes.
- **Only a Minor level reads the round**: Blocker and Major cannot be raised, so they skip the read.

## Corrections from building slice 2 (2026-12-11)

- **A delta needs a complete posted review.** A round after a degraded review, or one whose diff was cut, reads the
  whole change: otherwise what that review never saw is never read (V136, `PriorRun.complete`).
- **`PrepareHarnessReview`** still carries no round: the orchestrator reads the round where it writes the harness
  prompt (the launch); the prepare only reports whether the delta is known (`HarnessReviewPrepared.deltaFrom`).
- **An empty delta** (a Re-run of the same head, a push that only merged the target branch) reads the whole change.
- **The harness command** is not cut to the pull request's files; the preamble says how to list them, and the finish
  filter keeps only the pull request's lines. A harness gets a delta only when the forge confirms the ancestry, so never
  on Bitbucket.
- **Harness agent-entry runs** keep the merge-base command (no caller since 3b stopped).
- **A path-limited repository agent** whose files did not change since the last head reads its whole slice.
- **The "Reviewed the changes since…" line** was left out of slice 2 and found missing by its live test (spire-test
  #119): the result now names the head it read from (`ReviewResult.deltaFrom`, set by the worker on each path) and the
  orchestrator writes it into the round line, at any blocking level. A round that read the whole change writes no such
  line; the "could not be compared" line is not built.
- **The "as written" reconcile sentence** is locked (the RECONCILE suffix and harness rule 6), not in the editable
  persona, so a repository's own reconcile text keeps it.

## Corrections from building slice 4 (2026-12-12)

- **The round base is a `review_status` column** (V138 `round_base`), not a read of the stream after the last full-review
  request: the event payload that names the trigger is encrypted. A reset records the count of posted reviews in the same
  statement.
- **Degraded and partial reviews count as rounds** (slice 1 left it to slice 4): the author saw them, and slice 2 already
  makes the round after one read the whole change.
- **A retarget resets at the pull request's next webhook**, compared with `round_target_branch` (written only by the first
  admitted run and a reset): the reviewer ingress does not read GitHub's `edited` action, so a retarget alone changes
  nothing until then. On Bitbucket the target change arrives with the same head and is reset even though no run starts.
- **L's range is 0 or 2 to 20**, and a failed read or an invalid row is 8.
- **The `round_limit` hold lasts until a reset**, not one head (plan review): read literally, §6 held one head only, and
  the next push or a same-head Re-run approved, which defeats "the bot stops, a person decides". The persisted hold is
  read only at the limit, so raising the setting above the round releases it.
- **While a reset run is in flight or after it failed**, the review page and the land gate count at the repository's own
  level until the reset round posts (stricter, never looser).
- **The `LIMIT` line** (review of PR artyomsv/code-spire#539): "**Round 8, round limit.** Only a new Blocker is opened on
  this pull request from this round; any other new finding is listed for a person to decide." The §7 wording said no
  new finding is opened, which a posted Blocker contradicts.
- **A round below the limit releases an earlier hold** (the setting raised or turned off), so the land gate and the
  attention row follow the verdict; at the limit with an open Blocker the hold stays.
- **Declined matches are dropped before the scope and the limit** on every path, so a repeat of a declined finding is
  never counted as held back.

## Corrections from building slice 3 (2026-12-11)

- **Part of slice 3 shipped first** with PR #533: the reconcile reason rule and `PriorRun.decided` in the prompt.
- **A decline is recorded only for a person who may decide**, and an `acknowledged` with no such person's reply in the
  thread stays open on both paths (the harness path had no human-reply guard).
- **The decline closes the finding in the read model** (`findings_json`, `open_findings_json`, `posted_findings_json`
  and a declined `reconciliation_json` entry, one transaction); the blocking count did not read the carried columns.
  A verdict on a declined thread is dropped and a declined entry is never replaced, so a review in flight cannot reopen
  it. The aggregate keeps a declined thread in its thread map (`DECLINED`) instead of a new state field.
- **The match uses the line where the finding was declined**, not the forge's current line, so a place match also
  needs shared words. Tuned on the collected data: common words left out, text alone 70 %, within 3 lines 50 % (the
  spec's 60 % never matched and 30 % matched unrelated findings). Matched findings are named in the body, not only
  counted.
- **`PostComments.declined`** carries the declined list to the body; the worker had no prior run at post time.
- **THREAD_RESOLVED is GitHub only**; the harness reply keeps who may decide at prepare; the no-call Re-run is the API
  path only.
- **A resolved thread is still judged** (review of PR #538): a person usually resolves a thread after fixing the code,
  and a decline would drop the same defect when it comes back. A finding the model finds fixed stays RESOLVED; any other
  verdict on a thread a person resolved becomes the decline. The section 8 row "Thread resolved by a person — worker
  filter writes the verdict" keeps the decision in code, after the model's verdict.
- **The body names a person in a code span**, never an @-mention: every round's body would notify them again.

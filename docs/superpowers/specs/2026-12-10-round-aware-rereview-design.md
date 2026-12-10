# Round-aware re-review: a full review once, then the changes

Part of #391. Date: 2026-12-10. Status: design, not built.

Operator's direction (binding): **"The harness should do a full review on the initial step, and on follow-up
reviews check the diffs."** Everything else here is a call made to turn that into something buildable; each one is
marked **my call** and listed again at the end.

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
3. From a round threshold the review is verify-only, and a hard limit ends new findings.
4. A finding a person declined, or the bot withdrew, is closed, stays closed and is never raised again.
5. The same rules on the API path, the harness path and the agent merge.
6. Proven on production data before and after.

## Non-goals

- Changing round 1, the lenses, the agents or the verify pass.
- Changing what "Block approval at" means. It still decides which open severity blocks.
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

| Mode | Rounds | The model reads | A new finding is posted when |
|---|---|---|---|
| `FULL` | 1 | the whole change | always (today's behaviour) |
| `DELTA` | 2 to N-1 | the delta | it is on a delta line, or Major and above anywhere (today's rule) |
| `VERIFY_ONLY` | N to L-1 | the delta | it is Major or above **and** on a delta line |
| `LIMIT` | L and later | the delta | never |

- A BLOCKER is posted in every mode, anywhere (**my call**: a crash, data loss or security hole is never hidden
  by a round rule).
- **N, "Verify only from round":** a repository setting, default **3**, values 2 to 6 and Never (**my call**;
  beaver stops after 2 completed rounds). Never keeps `DELTA` for every later round.
- **L, the round limit:** one app setting `review.round-limit`, default **8**, not per repository (**my call**).
  Without it nothing guarantees an end: monorepo#1904 had 33 late Major findings on freshly changed lines.
- In every mode the open prior findings are verified. Verifying is never limited.
- A finding that is not posted is listed in the body (section 7), opens no thread and does not block.

### 3. The delta

The delta is **the lines changed between the last reviewed head and this head that are also changed lines of the
pull request's own diff at this head** (**my call**: the intersection). The second half removes lines that arrived
by merging the target branch, which GitHub's compare includes today (docs/UNVERIFIED.md, "The re-review scope
bound").

- The last reviewed head is `PriorRun.headCommit` (the last posted run), as today.
- Same head (a Re-run): the delta is empty. Prior findings are verified; no new finding is on a delta line.
- **The last head is unreachable, or is not an ancestor of this head** (force push, rebase): the delta is
  unknown. **My call:** the round reads the whole change, the round number does not reset, and only the severity
  half of the mode applies: `DELTA` bounds nothing (today's fail-open), `VERIFY_ONLY` posts Major and above
  anywhere, `LIMIT` posts nothing. The body says the earlier head could not be compared.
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
- **From round N** both paths add (prompt only): this is a late round; report a new finding only for a concrete
  bug, security issue or broken rule in the changed lines; an unlikely input is MINOR, not MAJOR; no polish; an
  empty list is the expected answer.
- **Reconcile, both paths** (prompt only): judge each prior finding as it was written. When its stated failure
  scenario no longer happens it is resolved; a different scenario is a new finding, never a "still open".

Why the model input changes at all, when the filter would be enough: it is the operator's direction, it is what
beaver does, a delta round is cheaper on an API key, and a model that never reads the old lines writes nothing
the filter must then drop and list.

### 5. Declined findings

A finding is **declined** when one of three things happens. All three need a person with push access who is not
the reviewer bot (`ReplyTrust`'s rule, measured by the worker).

| Source | What happened | Detected by |
|---|---|---|
| `RECONCILE` | The author gave a reason in the thread and reconcile answered `acknowledged` | the model's verdict (exists today) |
| `REPLY` | The author replied and the reply run withdrew the finding | a new machine-read part of the reply answer: `decision` = `stands` or `withdrawn`. `FollowUpGenerated` carries it; the prose alone never counts |
| `THREAD_RESOLVED` | A person resolved the bot's thread on the forge | the worker's thread read, which gains `resolved` and `resolvedBy` (stable id). The finding gets an `ACKNOWLEDGED` verdict in code, is left out of the reconcile prompt, and gets no reply |

- **A BLOCKER cannot be declined** by any of the three (**my call**). The reply prompt says so and the code
  ignores a decline of one; it needs a fix.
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

- Nothing changes in `ReviewVerdictDecision`'s rule: open findings at or above the repository's level block.
- A declined finding is closed, so it does not count. **A pull request reaches Approve once only declined
  findings remain.** The body lists them, so the approval says what it rests on.
- A finding listed and not posted (out of scope, late round) does not block, as today.
- `LIMIT`: if this round listed a new Major or above on a delta line and nothing tracked blocks, the review is a
  **Comment**, reason `round_limit`, and raises the attention row `REVIEW_ROUND_LIMIT` once per pull request
  (**my call**): the bot stops, a person decides. With nothing listed it approves.
- A decline in a reply does not post a new verdict by itself (**my call**, v1). The next push or Re-run does.
  A Re-run on an unchanged head with nothing open makes **no model call**: an empty result goes through the
  usual post step and carries the verdict.
- The factory land gate reads the same count and needs no change.

### 7. What the body tells the author

One line under the summary, on every round after the first:

- `DELTA`: "**Round 2.** Reviewed the changes since `abc1234`."
- `VERIFY_ONLY`: "**Round 4, verify only.** Open findings were checked against the changes since `abc1234`. A
  new finding is posted only when it is Major or above and on a changed line."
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
| Major and above only from round N | says so, with the severity wording | enforces | | severity is model text; the line half is what holds |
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

- Slice 1 at N = 3: of the 243 round-4+ Major threads above, at most 64 would be posted. Re-run with
  `NewFindingScope`'s real range rule and with rounds 3+ included, and record the number in the PR.
- Slice 3: how many later threads match an earlier closed thread at 3 lines and at 60 %, and a hand check of 20
  matches for wrong ones.

**After each slice is live** (two weeks, or 20 pull requests with a second round, whichever is later), against
the baseline above:

| Measure | Baseline | Target (**my call**) |
|---|---|---|
| Median rounds to approval | 4.5 | 3 or fewer |
| Pull requests that reached round 9 | 7 of 13 | none without a `REVIEW_ROUND_LIMIT` row |
| New threads per round, round N and later | 1 to 4 | 0.5 or fewer on average |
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
- **Severity drift.** If only Major is posted, the model may call more things Major, or BLOCKER to pass the
  valve. Measured as the share of BLOCKER and MAJOR per round before and after.
- **A person closes a real finding.** Anyone with push access can decline up to Major by resolving a thread,
  the author included. The approval names it and the timeline keeps who. A BLOCKER cannot be declined.
- **Agents that author as the operator's account** could learn to resolve threads. Open question 1.
- **A wrong match hides a new finding.** The drop is counted in the body; thresholds are tuned on data; a
  BLOCKER is exempt.
- **Rebases.** Each rebase gives one wide round (bounded by severity from round N). If the data shows this
  matters, keep a keyed hash of the reviewed added lines per file and take the delta from content. Not built.
- **A stricter default changes every repository on upgrade.** Never restores today's behaviour per repository.

## Rollout

- **Migrations** (next free is V134): `repository.verify_only_from_round INT NOT NULL DEFAULT 3` (0 is Never),
  checked to 0 or 2 to 6; `review_finding.declined_source`, `review_finding.declined_by`. The app setting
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
  ADR-047 (declined findings do not block; the `round_limit` hold), ADR-050 (the harness diff command and prompt
  per mode). No new ADR (**my call**).
- **docs/UNVERIFIED.md**, one entry per slice until live-proven: the modes on each forge; a force push and a
  target-branch merge live; the ancestor check per forge; the reply `decision` on a harness and on the API; the
  `resolvedBy` read on GitLab and Bitbucket (may not exist: then `THREAD_RESOLVED` is GitHub only and says so);
  the match thresholds; the round limit. Amend the existing scope-bound entry.

## Slices (one pull request at a time)

1. **Rounds, modes and the verify-only filter.** The round number, the repository setting and its screen, the
   mode on the commands, `NewFindingScope` per mode, the delta intersection and the ancestor check, the BLOCKER
   valve, the body lines, the late-round prompt paragraph. No change to what the model reads otherwise.
   *First because* it is deterministic, small, and removes most of the measured loop.
2. **The delta as model input** (the operator's direction in full). The API review call's diff, the harness diff
   command, the agents' slices, the reconcile "as written" sentence, prompt baselines and review-eval prompt files.
3. **Declined findings.** The event and command, the columns, the thread-resolved verdict, the reply `decision`,
   the carried list, the match filter, the body list, the no-call Re-run.
4. **The round limit and Re-run as full review.** The app setting, the `round_limit` hold, the attention row,
   the dashboard action, the target-branch reset.
5. **Acceptance.** The measurements of section 9 after each slice, in `docs/factory/`-style acceptance records.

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
- N is a repository setting, default 3, with Never. L is an app setting, default 8.
- The delta is the compare intersected with the pull request's own changed lines.
- Unknown delta: whole change for that round, severity rule only, number kept.
- A BLOCKER cannot be declined. Thread resolution by any person with push access declines up to Major.
- `FindingDeclined` as a domain event with coordinates only.
- Matching by place (3 lines, from the forge thread) or text (60 %), same file.
- No verdict is posted on a decline alone; a same-head Re-run with nothing open makes no model call.
- At the limit: a Comment and an attention row when a Major was listed.
- The targets in section 9, and the 1-in-5 audit bar.
- Slice order: the filter before the model input.
- Amend ADR-019, ADR-047 and ADR-050 rather than write a new ADR.

## Open questions for the operator

1. May the pull request's **author** decline a Major by resolving the thread, or only someone else with push
   access? Your agents post as your account, so "author included" lets an agent close its own findings.
2. Is **3** the right default for "Verify only from round", and should existing repositories get it on upgrade
   or start at Never?
3. At the **round limit**, is a Comment plus an attention row right, or should the bot approve with the listed
   items, or keep Request changes?
4. Should a **decline in a reply** post a new verdict at once (an Approve without a push), or wait for the next
   push or Re-run as designed?
5. Should a **BLOCKER** be declinable by an operator in the dashboard, since no one can decline it on the forge?

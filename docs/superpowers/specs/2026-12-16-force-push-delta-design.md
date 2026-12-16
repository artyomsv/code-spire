# The change since the last review, through a force push

Status: design, 2026-12-16. Amends section 2 (the inter-head diff) and section 4 (what a round reads) of
[the round-aware re-review design](2026-12-10-round-aware-rereview-design.md).

## Intent

When the author force-pushes or rebases, the reviewer still knows what changed since the last reviewed head. It compares
the pull request's own diff as it was then with the pull request's own diff now. New findings stay limited to the lines
that changed, and the API review reads only those lines, as it does after an ordinary push.

## Why (evidence)

- stukans/monorepo#2034 had 15 posted reviews. Two of them (the 2nd and the 4th) say "the previously reviewed head
  could not be compared, so new findings were not limited to lines changed since it". In those rounds every new
  finding was posted, wherever it was, and the model read the whole pull request again.
- The cause is in `InterHeadDiff.fetch`. When the forge says the prior head is not an ancestor of the new head (a force
  push or a rebase), the result is `Unreachable` and no compare is made. The forge's compare is three-dot
  (`prior...head`, from their merge base). After a rebase that merge base is the old base, so the compare would also
  hold every change merged in from the target branch. Refusing it was right. Nothing else took its place.
- `Unreachable` fails open in every reader: `NewFindingScope` bounds nothing, `RoundLimitScope` treats every line as the
  delta, `ReviewDelta` and `HarnessScope.deltaFrom` send the whole change.

## What changes

### 1. When the second try runs

`InterHeadDiff.Unreachable` gains a component, `rewritten`: true only when the forge answered that the prior head is
not an ancestor of the new head (`InterHeadDiff.fetch`, the `ancestry` check). Every other `Unreachable` (a failed or
refused compare, an empty or cut one) is not rewritten and keeps today's behaviour. A forge that cannot say (Bitbucket)
never takes the second try. A 404 on the ancestry read is also "not an ancestor" (a commit the forge no longer has, or
lost access); the second try then fails too and stays `Unreachable`.

### 2. The pull request then and now (`ForcePushDelta`, review worker, new)

For a rewritten `Unreachable`:

1. **The diff then.** `fetchCompareDiff(repo, then, priorHead)`, where `then` is the target branch head stored for the
   prior head (`ReviewBase`, `base#target`). The compare is three-dot (GitHub `compare/{base}...{head}`, GitLab
   `compare?from&to` without `straight`), so it starts at the merge base: the pull request's own diff as it was
   reviewed. **Nothing stored means no second try** (`Unreachable`): a branch name would go into the path unencoded,
   and `ReviewBase.limit` would empty the patches anyway.
2. **The diff now.** The pull request diff of this head, usable as `withinPullRequest` requires: of this head, not
   cut, at least one file, every hunk complete. The diff then must be complete (`DeltaLines.complete`) and have a
   file too.
3. **The interdiff, per file.** A file's changes are the ordered list of its added and removed lines, as text with
   trailing whitespace removed. The lists then and now are matched in order (the longest common subsequence), file by
   file (by new path; a deleted file by its old path):
   - An unmatched **added** line now is changed.
   - An unmatched **removed** line now marks the line that now stands at its place, as `DeltaLines.addHunk` does
     today (the next line, or the last one at the end of a hunk).
   - An added line then that is gone, with a line now added at its place (its line then moved by the offset of the matched
     line before or after it, give or take the lines gone there: a rebase may move lines between an earlier match and
     the edit), is an edit: only the line now is changed. This is the commonest force push, an amended fix.
   - An added line then that is gone with nothing added in its place, or a removal then that is gone (a restored
     target line), is an undo and makes the file whole: an undo can break code nobody touched. An ordinary push
     treats it the same way: its compare then changes a line outside the pull request's own diff
     (`DeltaPatches.inPullRequest`).
   - A file now that is not in the diff then, or whose list has more than 2,000 lines on either side, or that is
     binary, too large or has no hunks, is whole.
   - Matching in order means a reorder (a line moved above another) is never "no change": the moved line reads as
     gone in one place and added in another, so the file is whole.
4. **What the model reads (`patches`).** For each file now: the whole patch when the file is whole, otherwise its
   hunks that hold a changed line. A file the pull request deletes now and did not delete then is sent whole, as
   `DeltaPatches.selected` does. **No patches at all** (the model reads the whole change) when a file of the diff then
   is not in the diff now: it left the pull request, or the force push renamed it (a rename made by the force push is
   seen as one file leaving and one arriving).
5. **The result** is `Changed(priorHead, lines, patches, cut = true)`. It never passes through `Changed.within`:
   `withinPullRequest` already returns a cut delta as it is, and the interdiff's lines are the diff now's own.
   `ReviewBase.limit` still applies (a target branch that moved back empties the patches).

`ForcePushDelta` never throws; any fault is the rewritten `Unreachable` it was given.

### 3. The callers

Five places read the inter-head diff. Each gets the second try in one helper,
`InterHeadDiff.throughForcePush(diff, source, at, storedThen, now)`, called after it has the diff now:

| Caller | Today | Change |
|---|---|---|
| `InterHeadDiff.forReviewWithin` (API review) | has the diff | second try with it |
| `AgentDelta.interHead` (API agents) | has the diff | second try with it |
| `MergeWorker.interHead` (agent merge) | `PullRequestLines.files` only for `Changed` | also reads it for a rewritten `Unreachable` |
| `HarnessScope.bound` (harness finish) | same | same |
| `HarnessScope.deltaFrom` (harness prepare) | ancestry gate first | unchanged: the agent reads the whole change (section 5) |

`PullRequestLines.files` reads the diff for a `Changed` or a rewritten `Unreachable`, and for nothing else.

### 4. The scope bound and the note

`NewFindingScope` and `RoundLimitScope` read the recovered `Changed` as any other. The dropped-findings note names
it: "they are on lines this pull request did not change since the previously reviewed head `abc1234` (compared
through a force push)". `Changed` carries a flag `rewritten` for this; the `Unreachable` note stays for a delta that
could not be recovered.

A pure rebase (the pull request's own changes are the same) is an empty interdiff: every new finding below Major off
the changed lines (below Blocker from the round threshold) is dropped, as after a push that changed nothing in the pull
request. Its patches are empty, so the API model reads the whole change.

### 5. The harness agent still reads the whole change (my call)

A harness agent reads the delta with `git diff <prior head> HEAD` in its own checkout. After a force push the prior
head is not there: init fetches only the head and the target branch. `HarnessScope.deltaFrom` keeps its ancestry
gate. Only the bound at the finish uses the recovered delta, and that is what decides what is posted.

### 6. No stored diff (ADR-011)

Nothing new is stored. Both diffs are fetched when needed and dropped.

### 7. Declined findings

`DeclinedMatch.renames` reads renames from `Changed.patches()`. A recovered delta's patches are the pull request's
own, so a rename there is target path to pull request path, as for an ordinary push after `within`. A rename made by
the force push empties the patches (section 2, step 4), so a declined finding on the old path is not carried to the new
one: it may be reported again there (a limit, tested).

## What this does to stukans/monorepo#2034 (estimate)

Rounds 2 and 4 would have been bounded like the other rounds. How many of their findings would have been dropped is not
known: the bodies do not say which findings were off the changed lines. The force push would no longer make the model
read the whole pull request in those rounds on the API path. That PR ran on a harness, so the model would still have
read it whole (section 4); only the bound changes.

## Rollout

Review worker only. No migration, no contract change, no setting. A review worker from before this reads a force push
as today.

## Tests

- `ForcePushDeltaTest` (pure): an edited line is changed and its neighbours are not; a removal-only change marks its
  place line; a restored removal and an undone added line make the file whole; a swap of two lines is changed; a
  duplicated line is matched once; trailing whitespace is ignored; a new file, a binary, a too-large and a hunkless
  file are whole; a file over 2,000 lines is whole; a new deletion is sent whole; a file that left or was renamed by the
  force push empties the patches; a pure rebase is an empty delta with no patches; a diff then that is empty, cut or
  incomplete, or a fetch that throws, is the `Unreachable` given.
- `InterHeadDiffTest`: a refused ancestry is a rewritten `Unreachable`; a failed compare and an unknown ancestry are
  not; `throughForcePush` with no stored head stays `Unreachable`; a recovered delta passes `withinPullRequest`
  unchanged; `ReviewBase.limit` empties its patches when the target moved back.
- `NewFindingScopeTest`: the force-push note; a recovered delta drops an off-delta Minor and keeps an on-delta one.
- `ReviewDeltaTest`: a recovered delta sends its hunks from round 2; a pure rebase and a departed file send the whole
  change.
- `HarnessScopeTest`, `MergeWorker` test: the finish and the merge bound with the recovered delta; `deltaFrom` still
  gives the agent the whole change.
- `DeclinedMatchTest`: a rename made by the force push does not carry a declined finding (the stated limit).
- Each guard is mutation-checked: break the line, one test fails.

## Measurement

`spire-review-eval/scripts/rounds/` counts rounds with the `Unreachable` note today. After rollout, the count of that
note should fall, and the force-push note should appear instead. A live proof: a test pull request, one review, a force
push that edits one line and rebases, then the next review drops an off-delta Minor and names the force push.

## Out of scope, and limits

- Bitbucket force pushes: it cannot say whether a head is an ancestor, and compares anyway (unchanged).
- The harness agent reading the interdiff (section 5).
- Reconcile after a force push: prior findings are judged against the whole diff, as today.
- A large pull request: GitHub's compare has no paged form, so a diff then over 300 files or 20,000 lines is refused
  and the round stays `Unreachable`. GitLab's compare is null for a pure rename or a collapsed or too-large file. Both
  fail open; the measurement should expect a residue.
- That GitHub and GitLab still serve a commit a force push orphaned is not verified (docs/UNVERIFIED.md). For a GitLab
  merge request from a fork the prior head is in the fork, so expect the compare to fail.
- The round line ("Reviewed the changes since `abc1234`") does not say "through a force push"; the note does.
- Remembering listed findings between rounds: on stukans/monorepo#2034 almost no listed finding was listed twice, so a
  memory would hold back almost nothing (checked 2026-12-16).

## Fable review (2026-12-16) and what changed

Fable found that the first draft ignored removed lines, dropped a newly deleted file from what the model reads, treated
a reorder as no change, passed the recovered delta through `within`, missed `MergeWorker`, and gave the harness finish
no diff now on exactly the path that needs it. All are fixed above. Its other points are the limits in the section
above.

## Calls made in this design (not the operator's words)

1. Matching lines by text, in order, per file. A line whose text did not change but whose meaning did (its
   neighbours changed) counts as unchanged unless a neighbour's change marks it; the hunk the model reads still holds
   the neighbour.
2. An undo or a restored line makes its file whole, as an ordinary push does today.
3. The second try runs only when the forge said "not an ancestor", never for an unknown ancestry or a failed compare.
4. The harness agent keeps reading the whole change after a force push.
5. No second try without a stored target head.
6. Over 2,000 changed lines in a file on either side, the file is whole (the match is quadratic).

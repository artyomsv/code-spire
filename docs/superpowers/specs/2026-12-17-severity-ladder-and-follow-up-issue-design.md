# The severity ladder, documents that do not block, and the follow-up issue

Status: design, 2026-12-17. Not built. Amends the modes of
[the round-aware re-review design](2026-12-10-round-aware-rereview-design.md) and replaces
[the round limit design](2026-12-16-round-limit-blockers-and-majors-design.md) where they differ.

## Intent

A pull request reaches Approve in a few rounds with no person involved. What blocks gets stricter by round, a review
posts only what blocks, and everything else goes to one follow-up issue when the pull request merges.

## Why (evidence)

**stukans/monorepo#2056** (2026-12-16): 17 rounds at the time of analysis, 71 Major and 14 Minor findings, no Blocker.

- Approved in round 6. The author's agent pushed again to fix 4 Minor and 5 listed findings; rounds 7 to 17 followed.
- 45 of the 48 threads of rounds 7 to 17 are on one Markdown runbook. Each fix added text, and the text got findings.
- About 44 of the 71 Majors came from the fix of an earlier finding, or an incomplete one (judged by one agent).
- Both Majors of round 4 are on text written for findings that round 3 listed as not blocking.

**The earlier reviewer** (dotai `review-all`) skips most `.md` files, and after 2 rounds only verifies, posting a new
finding only when it is Critical or High on a changed line. Merged stukans/monorepo pull requests, by reviewed heads:

| Changed lines | Average rounds, beaver / mole | 8 rounds or more, beaver / mole |
|---|---|---|
| 200 to 800 | 2.4 / 2.9 | 0 of 221 / 1 of 23 |
| 800 to 2,000 | 2.6 / 4.3 | 0 of 41 / 6 of 32 |
| over 2,000 | 4.2 / 4.6 | 6 of 48 / 8 of 38 |

Different pull requests, dates and models: a hint, not a controlled test. Missed bugs were not measured.

## Operator's decisions (2026-12-17)

1. As little human involvement as possible.
2. The blocking level rises by round: Minor and above only for the first review, then Major, then only Blockers.
   Each step is configurable per repository.
3. Documents do not block.
4. Findings that do not block go to one follow-up issue per pull request.

## What changes

### 1. The ladder

| Round | A new finding is posted when it is | Setting on the repository |
|---|---|---|
| 1 | any severity | "Block approval at" (exists) |
| 2 to B-1 | Major or above on a changed line, or a Blocker anywhere | "Only Major and above block from round" (exists): default 3 becomes **2** |
| B and later | a Blocker, anywhere | new: "Only Blockers block from round", default **4**, 0 (never) or 2 to 20 |

- The table shows the defaults. The ladder never lowers a repository's own level: one that blocks at Blocker still does.
- **An open Major posted before round B still blocks** until it is fixed or declined. This needs no new counting rule:
  from round B no new Major is posted, so every open Major is an old one, and the count stays at Major. That set can only
  shrink; only a new Blocker can extend the loop.
- **Round 2 loses today's "Major anywhere" rule**, because the Major threshold moves to 2. A Major that round 1 missed
  on an unchanged line goes to the follow-up issue.
- From the Major threshold a Minor on a changed line is **no longer posted inline**. This reverses a decision of
  2026-12-10. Reason: an author agent treats every thread as work.
- After a force push whose delta is unknown, the severity rule still holds; only the changed-line rule fails open.
- The new setting replaces the app setting `review.round-limit` (`ReviewRoundLimit`, its resource and its field).
  `ReviewRound.Mode.LIMIT` becomes `BLOCKERS_ONLY`. The migration gives every repository 4, or 0 when the stored
  limit is 0.
- Existing repositories with the Major threshold at 3 move to 2. A stored 3 cannot be told from a chosen 3, so the
  release note must say it.

### 2. Documents do not block

- A finding on a document is posted in round 1 and never counts toward the verdict. From round 2 it is not posted.
- **Exception: a Blocker of category security** (a secret in a document) blocks in every round.
- A document is `*.md`, `*.mdx`, `*.adoc`, `*.rst` or `*.txt`, **except** files that change how software or an agent
  behaves: `CLAUDE.md`, `AGENTS.md`, `GEMINI.md`, `SKILL.md`, `copilot-instructions.md`, anything whose file or folder
  name starts with a dot (`.claude/`, `.github/`, `.codespire*`), anything under `prompts/`, `src/main/resources/`,
  `src/test/resources/` or a test data folder, and `requirements*.txt`, `constraints*.txt`, `CMakeLists.txt` and
  `robots.txt`.
- One pure class in `spire-contract` (`DocumentPaths`) decides, for the worker's scope and the orchestrator's count.
- Repository switch "Documents can block approval", default off.
- The verdict, the land gate (`WorkReview`) and the review page (`OpenFindingCounts`) must use the same count.
  `OpenFindingCounts` holds severities only today, so it must learn the path.

### 3. Data loss is graded as a Blocker

The REVIEW persona already says "BLOCKER = ... data loss", but on #2056 findings about lost usage records and restored
erasures were graded Major. From round B a wrong grade hides the finding, so the grade matters more.

- The definition gains one sentence: permanent loss or exposure of user data on a path that ordinary operation reaches is
  a Blocker; one that needs an unlikely combination of failures is a Major.
- `RoundPrompts.SEVERITY` gets a version for round B that keeps "never raise a finding only so that it blocks".
- Prompt text is a request. Measure it with the review evaluation before release.

### 4. The follow-up issue

- **Created when the pull request merges**, not at approval. A push after an approval would otherwise need edits to the
  issue, and a pull request closed unmerged would leave an orphan. `PullRequestClosed` already carries `MERGED`.
- **Content:** every open posted finding that did not block, and every finding a round did not post. For each: severity,
  path and line, message, and the commit it was found at. The issue says that a later commit may have fixed it.
- **Not included:** declined, fixed and superseded findings, Info and Nit. Duplicates are merged with the matcher that
  declined findings use. At most 50, then a count. No issue when nothing is left.
- **Storage:** the worker drops these findings today and sends a count. `ReviewResult` gains `deferred`, with a wither.
  The orchestrator stores them Tink-encrypted, outside the open set, so nothing counts or reconciles them.
- **Posting:** `cs.commands` gets `CreateFollowUpIssue`; the review worker writes it through a new optional port,
  `FollowUpIssueSink`. A claim `follow-up-issue` per review and a hidden marker in the issue stop a second issue after a
  redelivery. Text goes through `MarkdownHtmlEscape`.
- **Forges:** GitHub first, then GitLab. Bitbucket has none: the findings stay on the review page.
- **Permission:** the reviewer account must be able to create issues. A refusal raises an attention row and changes
  nothing else; the findings stay on the review page.
- The issue gets the label `review: follow-up` and never a label that starts factory work, so it cannot start a chain.
- Repository switch "Create a follow-up issue on merge", default on.

### 5. What the review says

> **Round 4.** From this round only a new Blocker is posted. 5 other findings do not block and need no change here: they
> go to a follow-up issue when this pull request merges.

- A count, never a list: a list was read as work on stukans/monorepo#2034 and #2056. The review page shows them.
- An Approve adds: "No further push is needed."

### 6. The author's rule (outside this repository)

Agents that write pull requests need the same rule: fix or decline what blocks; after Approve, merge. It replaces "All
findings are fixed before it is merged" in the stukans/monorepo delivery plan. Without it an agent can still push after
an approval.

## What this does to #2056 (estimate, not a replay)

Round 4 had 2 new Majors and no older Major open, so it would approve: 4 rounds, not 17. Two things can change that: a
code finding that section 3 now grades as a Blocker, and a different course of fixes once fewer findings are posted.

**The price:** rounds 10 to 13 found real bugs in older code (two results that miss each other, a stale answer row).
After an approval in round 4 no later round runs, so nothing finds them and they are not in the follow-up issue either.

## Build order

1. Slice 1: the ladder, the document rule, the round text and the grading sentence. This ends the loop.
2. Slice 2: `deferred`, its storage and the review page.
3. Slice 3: the follow-up issue on GitHub. Then GitLab.

Ship slices 1 and 2 in one release, or the findings that are not posted are lost. The review text names the follow-up
issue only from slice 3.

Rollout: the orchestrator sends the new setting on the command. An old worker ignores it and reviews by the old rules,
so roll the **worker first**. A new worker that gets no such setting keeps today's behaviour.

## Tests

Each guard is mutation-checked.

- Scope: each severity, on and off the delta, in rounds 1, 2, 3, 4 and 5, with an unknown delta and on a same-head Re-run.
- A Major from round 3 still open in round 4 requests changes; a new Major in round 4 approves and is deferred.
- A repository at Blocker, and both settings at 0.
- Documents: a Major in a runbook does not block in round 1; a security Blocker does; `CLAUDE.md` does.
- The verdict, the land gate and the review page give the same count for one fixture.
- Merge creates one issue, a redelivery none, an unmerged close none, nothing deferred none, a refusal an attention row.

## Measurement

- Before release: replay #2056 and #2034 from stored findings (rounds to approve, what is deferred), and run the
  evaluation for the grading sentence.
- After: rounds per merged pull request, the share with 5 or more, and the share of follow-up findings that a person
  later calls a real bug. The last number says whether the ladder is too loose.

## Calls made in this design (not the operator's words)

1. The issue is created at merge, not at approval.
2. An old open Major still blocks from round B (proposed to the operator on 2026-12-17, no objection).
3. From the Major threshold, Minor findings are not posted inline.
4. A security Blocker in a document still blocks.
5. The per-repository setting replaces the app-wide round limit.
6. No hand-over to a person: the set of old Majors only shrinks, so it is not needed.

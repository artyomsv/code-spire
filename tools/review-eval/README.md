# Review evaluation

Measures whether a change to the review prompt finds more of the issues authors fix, without more noise.
Design: `docs/superpowers/specs/2026-12-03-review-quality-design.md`, increment 1.

## The set

`set/<pr>.json` holds every inline finding mole (`code-spire-mole`) and beaver (`code-spire-beaver`) left on
one merged pull request, labelled from its history:

- **fixed:** the thread was resolved and a later commit changed the cited lines (within 3 lines);
- **rejected:** resolved or answered, and the cited lines did not change;
- **unclear:** anything else, including a file that is gone.

`issues` is the ground truth, filled by a person: one issue per distinct defect among the `fixed` findings
of both bots. Two findings are one issue when they cite the same file, within a few lines, about the same
defect. Each issue has a class: `correctness`, `security`, `tests`, `docs` or `rules`.

## Commands

```bash
node tools/review-eval/collect.mjs --pr 485        # reads gh and git only; writes set/485.json
node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
node tools/review-eval/score.mjs --tag baseline
```

- `replay.mjs` runs `codex exec` read-only on the first-reviewed head in a scratch clone, with the target
  branch kept as `refs/spire-base/<target>`. **It spends seat or key usage**, so it refuses to start
  without `--yes-spend`. It never posts: the child gets no forge token.
- The replay's `context.md` holds the pull request's title and body only, the same for every prompt version.
- `prompt.txt` is the default first-review harness prompt. `ReviewEvalPromptFileTest` fails in CI when it no
  longer matches the Java that composes it; replace the file with the expected text from that failure.
- `score.mjs` prints candidate matches (same file, within 10 lines) for each replay without a
  `<pr>-<run>.matches.json`. A person confirms them in that file:
  `{ "matched": [{ "issueId": "I1", "findingIndex": 0 }], "rejectedFindingIndexes": [] }`.
  `rejectedFindingIndexes` lists replay findings that match a `rejected` finding.

## The set today

12 merged pull requests from #456 on with at least one fixed finding (collected 2026-12-03). The
issues were grouped from the finding titles, and from the threads where two findings might be one defect.

| PR | mole | beaver | fixed | rejected | unclear | issues | in scope |
|---|---|---|---|---|---|---|---|
| #456 | 5 | 21 | 24 | 2 | 0 | 23 | 12 |
| #457 | 7 | 16 | 20 | 1 | 2 | 19 | 5 |
| #458 | 0 | 7 | 4 | 3 | 0 | 3 | 2 |
| #459 | 0 | 3 | 2 | 1 | 0 | 2 | 2 |
| #461 | 28 | 29 | 48 | 9 | 0 | 44 | 4 |
| #462 | 2 | 1 | 3 | 0 | 0 | 3 | 0 |
| #467 | 2 | 2 | 4 | 0 | 0 | 4 | 0 |
| #468 | 17 | 0 | 14 | 3 | 0 | 14 | 0 |
| #483 | 0 | 1 | 1 | 0 | 0 | 1 | 1 |
| #484 | 0 | 2 | 2 | 0 | 0 | 2 | 2 |
| #485 | 2 | 5 | 6 | 1 | 0 | 6 | 4 |
| #486 | 1 | 2 | 3 | 0 | 0 | 2 | 2 |
| **all** | | | 131 | 20 | 2 | 123 | 34 |

In-scope issues per class: correctness 15, docs 6, rules 11, security 1, tests 1.

**In scope** means a replay of the first-reviewed head can find it: one of the issue's findings was raised on
that head, or its cited line's text is in that file there on a line the first head's change adds. The text must
be distinctive: at least 12 characters with a letter or digit, so a line like `}` proves nothing. Such a finding
gets `firstHeadLine`, its line at the first head (the nearest copy), and candidate matching uses that line.
This is a heuristic: a person who checked the code may set `"inScope": true` or `false` on an issue, and that
decides. Issues out of scope stay in the set but are not scored, and the mean recall leaves out pull requests
with no in-scope issue. A finding whose file is gone at the merged head is `unclear`.

## Results

Not measured yet. The baseline is two replays of the current prompt (tag `baseline`).

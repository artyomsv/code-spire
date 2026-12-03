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

## Results

Not measured yet.

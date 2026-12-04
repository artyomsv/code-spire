# Review evaluation

Measures whether a change to the review prompt finds more of the issues authors fix, without more noise.
Design: `docs/superpowers/specs/2026-12-03-review-quality-design.md`, increment 1.

## The set

`set/<pr>.json` holds every inline finding mole (`code-spire-mole`) and beaver (`code-spire-beaver`) left on
one merged pull request, labelled from its history:

- **fixed:** the thread was resolved and a later commit changed the cited lines (within 3 lines);
- **rejected:** resolved or answered, and the cited lines did not change;
- **unclear:** anything else, including a file that is gone at the merged head.

Each finding keeps `commit`, the head it was raised on. `heads` lists those commits in review order.

`issues` is the ground truth, filled by a person: one issue per distinct defect among the `fixed` findings
of both bots. Two findings are one issue when they cite the same file, within a few lines, about the same
defect. Each issue has a class: `correctness`, `security`, `tests`, `docs` or `rules`.

## How a replay is scored

A replay runs on **every head** in `heads`, the way the bots saw the pull request round by round. An issue
counts as found only when the replay of a head it was raised on reports it: there the defect is known to exist,
at the finding's own line, so no line remapping is needed. A pull request's recall is the share of its issues
found; the mean recall leaves out pull requests with no issue. The rejected share is the share of all replay
findings that match a `rejected` finding.

## Commands

```bash
node tools/review-eval/collect.mjs --pr 485        # reads gh and git only; writes set/485.json, keeps issues
node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
node tools/review-eval/score.mjs --tag baseline
```

- `replay.mjs` runs `codex exec` once per head inside a container of the product's Codex agent image
  (`ghcr.io/artyomsv/spire-agent-codex:0.1.4`, Codex CLI 0.156.1; needs Docker), with model `gpt-6-astra` and
  effort `high` unless `--image` / `--model` / `--effort` say otherwise, and with the switches the product's
  Codex adapter sets for a review on a seat: no plugins, analytics or apps, and no project guidance files
  (`project_doc_max_bytes=0`). It writes `runs/<tag>/<pr>-<head7>-<run>.json` and skips a head whose file
  exists, so a stopped run resumes. **It spends seat or key usage**, so it refuses to start without
  `--yes-spend` (`replay.cli.test.mjs` holds that refusal). `--head <sha>` replays one head.
- **What the agent can see.** Each head runs in its own repository with only that head and its base, as
  `refs/spire-base/<target>`: no remote, no other branch, no later commit, so no later fix and no answer set
  (`checkout.mjs`, `checkout.test.mjs`). The container mounts only that checkout at `/workspace`, the inputs
  read-only at `/inputs`, its own Codex home (a sign-in copy with no refresh token) and an output folder
  (`containerArguments`): no host folder, no other clone, no forge token, no Docker socket. That is the filesystem
  boundary. The network boundary is the product's egress proxy (`ghcr.io/artyomsv/spire-egress-proxy:0.1.4`,
  `egressProxyConfig`): the container sits on an internal Docker network with no route out, and the proxy, its
  only exit, allows CONNECT to the model host of the sign-in's kind on 443 (`chatgpt.com` for a seat, `api.openai.com` for a key, `modelHosts`) and refuses every other host, so `git fetch` from GitHub fails.
  On a host with user ids the container runs as the host user, so it can read and write its bind mounts.
- **What counts as done.** The transcript is kept beside the answer (`.log`, not committed). A head whose agent
  ran a command outside `/workspace` or `/inputs`, or named the operator's projects, the answer set or the
  operator's own agent setup records nothing (`auditTranscript`). So does an answer without the review
  contract's shape: no findings array, a summary that is not text, or a bad finding (a missing summary is empty, as the product reads it) (`validateAnswer`). Such a head stays
  retryable. Summary words never discard a paid answer: an empty answer whose summary may say the review was not
  done ("could not", "blocked") is kept with a `.check` file beside it (`needsOperatorCheck`), written before
  the answer, so a failed write leaves the head pending rather than unchecked (`recordAnswer`). `score.mjs` skips
  that head until a person reads it and deletes the `.check` file to keep it, or deletes both to replay it.
- The replay's `context.md` holds the pull request's title and body only, the same for every prompt version.
- `prompt.txt` is the default first-review harness prompt. `ReviewEvalPromptFileTest` fails in CI when it no
  longer matches the Java that composes it; replace the file with the expected text from that failure.
- `score.mjs` prints candidate matches (same file, within 10 lines of a finding raised on that head) for each
  head replay without a `<pr>-<head7>-<run>.matches.json`. A person confirms them in that file:
  `{ "matched": [{ "issueId": "I1", "findingIndex": 0 }], "rejectedFindingIndexes": [] }`.
  A pull request is scored for a run once all its heads have a match file. A match file is checked against its
  replay first (`validateMatches`): an index outside the findings, an issue not raised on that head, or a
  repeated rejection stops the pull request's score with the file's problem named.

## The set today

12 merged pull requests from #456 on with at least one fixed finding (collected 2026-12-03). The issues were
grouped from the finding titles, and from the threads where two findings might be one defect.

| PR | mole | beaver | fixed | rejected | unclear | issues | heads |
|---|---|---|---|---|---|---|---|
| #456 | 5 | 21 | 24 | 2 | 0 | 23 | 7 |
| #457 | 7 | 16 | 20 | 1 | 2 | 20 | 12 |
| #458 | 0 | 7 | 4 | 3 | 0 | 3 | 2 |
| #459 | 0 | 3 | 2 | 1 | 0 | 2 | 1 |
| #461 | 28 | 29 | 48 | 9 | 0 | 44 | 19 |
| #462 | 2 | 1 | 3 | 0 | 0 | 3 | 3 |
| #467 | 2 | 2 | 4 | 0 | 0 | 4 | 2 |
| #468 | 17 | 0 | 14 | 3 | 0 | 14 | 7 |
| #483 | 0 | 1 | 1 | 0 | 0 | 1 | 1 |
| #484 | 0 | 2 | 2 | 0 | 0 | 2 | 1 |
| #485 | 2 | 5 | 6 | 1 | 0 | 6 | 3 |
| #486 | 1 | 2 | 3 | 0 | 0 | 2 | 1 |
| **all** | | | 131 | 20 | 2 | 124 | 59 |

Issues per class: correctness 58, docs 16, rules 34, security 8, tests 8.

## Results

### Baseline (tag `baseline`, measured 2026-12-03)

The prompt before increment 2a (master at `f6de2a9f`), Codex CLI 0.156.1 in `spire-agent-codex:0.1.4`, model
`gpt-6-astra`, effort `high`, behind the egress proxy. Run 1 covers all 59 heads; run 2 repeats #458, #485 and #486.
Matches were judged per head by one agent and re-judged by a second (README rule above); the second dropped none
and added none. The match files are `runs/baseline/*.matches.json`.

| PR | issues | found (run 1) | recall | replay findings | rejected share |
|---|---|---|---|---|---|
| #456 | 23 | 3 | 0.13 | 6 | 0.00 |
| #457 | 20 | 2 | 0.10 | 27 | 0.00 |
| #458 | 3 | 0 | 0.00 | 3 | 0.33 |
| #459 | 2 | 1 | 0.50 | 1 | 0.00 |
| #461 | 44 | 3 | 0.07 | 39 | 0.03 |
| #462 | 3 | 1 | 0.33 | 2 | 0.00 |
| #467 | 4 | 2 | 0.50 | 4 | 0.00 |
| #468 | 14 | 7 | 0.50 | 18 | 0.06 |
| #483 | 1 | 0 | 0.00 | 0 | 0.00 |
| #484 | 2 | 0 | 0.00 | 0 | 0.00 |
| #485 | 6 | 1 | 0.17 | 5 | 0.20 |
| #486 | 2 | 1 | 0.50 | 1 | 0.00 |
| **all** | 124 | 21 | **0.233** mean (0.17 pooled) | 106 | 0.051 mean |

- **Recall by class:** correctness only. No rules, docs, tests or security issue was found in any pull request.
- **Spread:** run 2 gave the same recall and rejected share as run 1 on all three pull requests (0.00, 0.17, 0.50).
  Three small pull requests are a weak sample, so the spread is stated as "no difference seen", not as zero.
- Increment 2a is measured against these numbers: mean recall above 0.233, rejected share under 0.25.

`runs/baseline-local` holds 39 earlier answers from the host's Codex CLI (0.166.0) before the container. Their
transcripts pass the audit, but they ran outside a filesystem boundary and on another CLI version, so they are
kept for reference only and never mixed into the baseline.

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

A replay runs on **every head** in `heads`, the way the bots saw the pull request round by round. `score.mjs`
prints recall under two rules:

- **raised** (the strict rule, the only one before 2026-12-08): an issue counts as found only when the replay of a
  head it was raised on reports it. There the defect is known to exist, at the finding's own line, so no line
  remapping is needed. `--strict-heads` prints this rule alone, in the output earlier reports used.
- **later**: the raised rule, plus an issue of head H counts as found on a later head H' of the same pull request
  (later in `heads`, and the issue not raised on H' itself) when a person matched a finding of H' to it
  (`laterMatched` in H''s match file) **and** the issue's cited lines are unchanged from H to H':
  `git diff --unified=0 H H' -- <path>` has no hunk whose old side comes within 3 lines of the cited line (the
  slack the `fixed` label uses). A deleted or renamed file is one hunk over every line, so it is changed. An issue
  with several anchors on earlier heads counts when any one of them is unchanged. Each head is a fresh first
  review, so a defect left in place is still there to be found; the strict rule missed such finds.

The git check reads the repository the tool sits in (`--repo` names another); a head missing from it is named in
the output and its later matches are not credited. A pull request's recall is the share of its issues found; the
mean recall leaves out pull requests with no issue, and the pooled recall is all issues found over all issues. The
rejected share is the share of all replay findings that match a `rejected` finding.

**Noise per distinct defect.** Every head is a fresh first review, so one defect left in place is reported again on
each later head. Next to the finding count, `score.mjs` prints `unmatched` (findings matched to no issue under either
rule, summed over heads) and `distinct unmatched`: the number of (pull request, file, `category`) groups those fall
in, across the heads of one run (`noise.mjs`; a finding with no category is `UNCATEGORISED`).

## Commands

```bash
node tools/review-eval/collect.mjs --pr 485        # reads gh and git only; writes set/485.json, keeps issues
node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
node tools/review-eval/score.mjs --tag baseline                 # both rules, and distinct unmatched
node tools/review-eval/score.mjs --tag baseline --strict-heads  # the raised-head rule alone, as earlier reports
node tools/review-eval/candidates.mjs --tag baseline            # candidate matches to confirm; writes nothing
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
  repeated rejection stops the pull request's score with the file's problem named. A match under the later rule
  goes in an optional `"laterMatched": [{ "issueId": "I4", "findingIndex": 12 }]`, for an issue raised only on an
  earlier head (`validateLaterMatches`); the strict rule ignores it, and a pair whose lines changed is listed as
  not credited.
- `candidates.mjs --tag <tag> [--window 10] [--repo <dir>]` lists candidates by the same file rule and writes
  nothing. A head with no match file gets its `matched` candidates and its `laterMatched` ones; a head with a match
  file gets only the `laterMatched` candidates its file does not hold yet. A later candidate is listed only when its
  issue's lines are unchanged (or unreadable, so marked); one whose lines changed is counted, not listed.

## Per-agent harness replay

Review agents, increment 3: a harness review at Thorough runs one review run per built-in agent. The replay does the
same, with the product's own composed prompt for each agent (`prompts/agents/<agent>.txt`, pinned to
`HarnessAgentPrompt` by `ReviewEvalAgentPromptFilesTest`):

```bash
node tools/review-eval/replay.mjs --pr 485 --run 1 --tag agents-thorough \
  --agents security,correctness,rules,tests --max-runs 12 --yes-spend
node tools/review-eval/score.mjs --tag agents-thorough --agents security,correctness,rules,tests
```

- Each head runs once per agent, each run on a fresh checkout, and writes `runs/<tag>/<pr>-<head7>-<run>@<agent>.json`.
  The answer's findings are tagged with the agent in the tool, as the product tags them in code, and carry `usage.tokens`
  when codex printed a token count in the transcript (null when it did not; the line read is `tokens used`, not
  measured against every CLI version). A head is pending while any agent's file is missing; only the missing agents run.
- **The run count is agreed first.** Every run spends seat or key usage. `--max-runs` is required with `--agents`,
  and the tool refuses to start, naming the count, when more runs are pending than that (`replay.cli.test.mjs`). The
  product owner names the pull requests, the seat and the count before any paid run, per run. Thorough is four runs per
  head: 236 runs on the whole set, against 59 for one run per head.
- `score.mjs --agents` writes each head's union (`<pr>-<head7>-<run>.json`, never over an existing one) once every
  agent's file exists and none waits for a person, then matches and scores it like any replay. It prints each agent's
  finding count and tokens, and the union's raw count and its count after de-duplication by `sameDefect`
  (`agents.mjs`, a port of the product's `FindingMerge.sameDefect`, pinned only by the cases `agents.test.mjs` shares
  with `FindingMergeTest`). The product's merge, caps and 7a are not run here: recall is the union's.
- A union stores its `sources`: the selected agents and a hash of each agent's answer (`unions.mjs`). It and its match
  file are reused only for the same sources; another `--agents` selection or a changed answer refuses, naming the head,
  until the union and its match file are deleted, regenerated and matched again. With `--agents` only the unions of
  this pass are scored, so a head waiting for an agent is never scored from an older union (`unions.test.mjs`).
- The set's target branch has no agent files, so Standard equals Economy on this set; only built-in agents are replayed.

## API replay

The harness replay above measures a review run on a harness. The API replay measures the product's API path at a
review depth (review agents 2c): `spire-review-eval` runs the review worker's own classes on every head, so the
prompt, the agent plan (`AgentPlan.forApi`), the parallel agent calls, the caps, the merge (`FindingMerge`), the 7a
rule and the 7c verify call are the product's, not copies. It runs only as the manual GitHub Actions job
`.github/workflows/review-eval-api.yml`, never on a developer's machine, because it spends real API money.

**Once:** add the repository secret `REVIEW_EVAL_API_KEY` (Settings -> Secrets and variables -> Actions), the API
key of the provider the replay calls. Only the replay step reads it. **Dispatching the workflow sends
`REVIEW_EVAL_API_KEY` to the `base-url` you enter**, so enter only the provider's own endpoint: the job refuses a URL
that is not https (plain http only to `localhost`), or that carries user info, a query or a fragment.

**Start a run:** Actions -> `review-eval-api` -> Run workflow, or

```bash
gh workflow run review-eval-api.yml --ref <branch> -f tag=api-thorough -f depth=thorough \
  -f provider-type=openai -f base-url=https://api.openai.com/v1 -f model=<the review model> \
  -f spend-cap-usd=40.00 -f verify=true -f prs="458 485 486"
```

- `model` must be in `ai-catalog/v1/catalog.yaml`: its prices are the spend cap's. Before each batch of calls (one
  review call, all agent calls of one head, or one verify call) the job estimates the batch's most expensive case
  (each prompt's input bound at the dearer of the input and cache-write rates, plus the whole output cap at the
  dearer of the output and reasoning rates) and stops when that would take the spend past `spend-cap-usd` (default
  $40.00). The input bound is proven, not estimated: every token covers at least one byte, so it is the UTF-8 bytes
  of the messages plus 16 tokens per message and 16 per request for framing. A failed call counts its estimate as
  spent; a call whose cost cannot be priced stops every later one. The job summary
  says how much was spent and why it stopped.
- **Long-context tiers are refused.** The catalog prices only the short-context rates (`ai-catalog/PRICES-REVIEW.md`,
  "Long-context tiers are not modelled"), so the replay keeps every call under the tiers it names: above 272,000
  input tokens on every OpenAI model, above 100,000 on Claude Haiku 5.5 (`PriceTiers`). On those models the window
  the product sizes a review to is 3/10 of the tier, so a large diff is clipped sooner than the product would clip
  it; a prompt whose input bound still crosses the tier fails its head before the call; a call whose reported input
  crosses it is recorded with the note `unpriced long-context tier` and no cost, and stops the run.
- `reasoning-effort` (`catalog`, `low`, `medium` or `high`; default `catalog`) is the reasoning effort every
  call sends: `catalog` sends the model's `api.reasoningEffort` (none when it is null), the others replace it. Each
  file's `replay` records the effort sent (`reasoningEffort`) and `reasoningEffortFrom` (`catalog` or `input`).
  Only `openai` sends a reasoning effort: on `anthropic` or `gemini` the native client leaves it out, so `low`,
  `medium` and `high` are refused at start and the files record none sent. A tag holds one effort: a run whose
  effort differs from a file already in `runs/<tag>/` is refused before any call, so use a new tag. A file whose
  effort cannot be established refuses the run too: a harness answer (no `replay`), a file of unknown origin, or an
  API replay written before `reasoningEffort` was recorded (score.mjs would refuse it beside a recorded effort).
- `provider-type` and `base-url` are a provider's type and base URL as Settings -> AI providers takes them (`openai` for
  OpenAI or any OpenAI-compatible endpoint, `anthropic`, `gemini`).
- `prs` limits the run to some pull requests; empty replays the whole set. A head whose file is already in
  `runs/<tag>/` of the checked-out branch is skipped, so a stopped run resumes when its files are committed.
- `agents-dir` (optional) is a folder in the repository whose `.md` agent files are added to `.codespire.d/` as of
  the base. The set's bases hold no agent file, so without one Standard plans the same single call as Economy.
- Each head is a first review: the pull request's title and body, the diff from its base (three dots, as a forge's
  pull request diff), and the rule and agent files of `.codespire` and `.codespire.d/` at the set's base, selected
  for the changed paths as the review worker selects them. No linked issue, document, code context or CI state is
  gathered, as in the harness replay.

**Score it:** download the artifact `review-eval-api-<tag>-<run id>` into `runs/<tag>/`, then match and score as
above:

```bash
gh run download <run id> -n review-eval-api-<tag>-<run id> -D tools/review-eval/runs/<tag>
node tools/review-eval/score.mjs --tag <tag>
```

Each file has the shape `score.mjs` reads (`summary`, `findings` with `path`, `line`, `severity`, `message`), plus
`replay`: the depth, the model, each paid call's tokens by type and its cost in millicents, the head's cost, and what
the product's steps dropped (`unprovenDropped`, `verifyDropped`, `failedAgents`). A head whose answer could not be
read writes no file and stays pending. The cost per review at a depth is the mean of `replay.costMillicents` over the
heads of a tag.

`score.mjs` refuses a tag whose answers have more than one origin, naming each origin's files: API replays at two
efforts (a file without `replay.reasoningEffort` is its own effort, "unrecorded"), or API replays beside harness
answers. Two workflow runs under one tag write separate artifacts and never see each other's files, so the scorer
is where a mix is caught.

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

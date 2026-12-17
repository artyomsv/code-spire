# Round measurement

Measures whether round-aware re-review ends review loops: spec
`docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md`, section 9. Plain Node, no dependencies, and `gh`
signed in to an account that can read the pull requests.

## When

Each slice is measured after it has been live for two weeks, or for 20 pull requests with a second round, whichever
is later. Use `--since` with the date the release reached the reviewer, so earlier rounds do not mix in.

## Steps

1. `node collect.mjs owner/repo#N ...` — one file per pull request in `data/`: every Code Spire review mole posted
   (any state, a Comment and a dismissed review included), its whole body, and mole's threads with their replies.
2. `node measure.mjs [--n 3] [--since YYYY-MM-DD] [--json]` — section 9's table, per pull request and in total.
3. `node audit.mjs [--count 30]` — writes `data/audit.md`, the findings listed and not posted, Major first, as a
   checklist for the hand audit (more than 1 in 5 real bugs: raise N or apply the spec's mitigation).
4. `node delta.mjs owner/repo#N ...` — optional: for each thread from round 2 on, whether its line was added since
   the previous round's head (the evidence in spec section 1).
5. `node ladder.mjs data/<file>.json ... [--major 2] [--blockers 4] [--documents-block]` — optional: replays the
   severity ladder (`docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md`) over the collected
   findings: what each round would have posted, and the first round that would have approved. It assumes a repository
   at "Block approval at: Minor", takes a posted Major to be on a changed line, and cannot know what the author would
   have pushed instead.

The results go into an acceptance record under `docs/factory/`. **`data/` is git-ignored and never committed:** the
bodies and threads quote private code.

## How the numbers are read

- **A round** is a review whose body starts `### Code Spire review (`.
- **Its outcome:** `approve`, `changes`, `hold` (an approval held back by CI, a partial review, an agent that did not
  finish, the round limit, or any Comment on a repository where mole approves natively), `degraded` (no verdict),
  `unknown` (dismissed, with no state in the timeline and no verdict line; a dismissed review otherwise takes the
  state the timeline's `review_dismissed` event gives it, since a push dismisses a stale approval), `ambiguous` (at the limit, on a repository where mole never approves, with
  no Major held; never counted as approved).
- **Round numbers** are positions in the pull request. The body's own `**Round N` is compared and differences are
  counted: Re-run as full review and a retarget restart the bot's count.
- **N** is read from `From round N` in a body; `--n` covers a pull request whose bodies never name it.
- **The round limit's attention row** is in the database, not on the forge: "held by the round limit" counts held
  rounds with the limit line.
- **Approved with an open finding below Major** takes the bot's own count on the approving round; without it, the
  unresolved below-Major threads opened before the approval (marked `threads`).

`lib.mjs` holds every pattern (the review text, the reference form and the patch reader), each beside the production
class whose text it mirrors. A change to that text needs the same change here; `lib.test.mjs` runs in CI.
`forge.mjs` holds the `gh` calls that collect.mjs and delta.mjs share.

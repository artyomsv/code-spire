# Review agents: one review, several focused reviewers

Part of #391. This replaces increment 8 of `2026-12-03-review-quality-design.md` ("decide on the deferred options"):
the operator decided on 2026-12-05 to build review agents. The evaluation replay of the current prompt (tag `7c`)
gives the numbers that say which lenses need an agent first.

## Intent

Today one model call (API) or one agent run (harness) applies four lenses to the whole change. Beaver, the reviewer
mole is meant to replace, runs a separate agent per concern (security, code quality, rules, tests), and each one
misses less because it looks at one thing. The operator wants the same for mole, defined where the repository's
rules already live, so a team can add a reviewer for its own concern (database migrations, accessibility, a public
API) without a Code Spire release.

## Goals

- **A review is a set of agents.** Four built-in agents (security, correctness, rules, tests) always exist; a
  repository adds its own as files in `.codespire.d/`.
- **Both run modes on a harness, one on the API.** The operator picks, per repository:
  - on a harness: **separate runs** (one run per agent) or **helpers inside one run** (the run's agent starts
    sub-agents);
  - on an API key: **separate runs** only.
- **Depth is a setting.** A repository picks a review depth; an agent file may override how that agent runs.
- **API reviews stay affordable.** Gating, per-agent diff slices, prompt caching, a model per agent and a cost guard
  keep a multi-agent API review far below "N times one review".
- **Measured.** Each agent's charge is visible; the evaluation set measures recall per class before and after.

## Non-goals

- Agents that edit code, run builds or call tools beyond reading the checkout (reviews stay read-only).
- A marketplace or shared library of agent files across repositories (a team copies files).
- Changing the verdict rule: the verdict is still decided from the merged findings (ADR-047).

## Anti-goals (a failure even if it works)

- A repository with no agent files reviewing differently from today, or costing more, at the default depth.
- A pull request steering its own review: an agent file the PR adds or edits must not review that PR.
- A surprise bill: no setting combination may multiply API cost silently; every fallback is said in the summary.
- Duplicate comments: two agents finding the same defect must post one finding.

## Constraints

- Agent files are read from the **target branch**, as rule files are (design §2 of the review-quality spec).
- Everything between components stays an async command/event; charges per call kind stay in the ledger.
- Findings and agent text that quote source are encrypted at rest; agent files are not secret but are stored only as
  names and digests, never as text, outside the review's own prompt.
- The 7a scenario rule, the 7b/7c verify pass, the 4b rule severity cap and the 3 re-review scope bound apply to the
  merged findings exactly as today.
- Claude Code reviews keep `--bare --safe-mode --strict-mcp-config`; helper mode must be proven under them before it
  is offered for Claude Code (likewise for Codex under the product's switches).

## The design

### 1. Agents

- **Built-in agents.** The four locked lens bases become four agents: `security`, `correctness`, `rules`, `tests`.
  Their text stays locked (`PromptCatalog`); the operator's lens additions (Settings → Prompts) stay additions to
  them.
- **Repository agents.** A Markdown file in `.codespire.d/` whose header says `kind: agent`:

  ```markdown
  ---
  kind: agent
  name: migrations            # unique per repository; [a-z0-9-], at most 32 characters
  paths: ["**/db/migration/**"]   # run only when the change touches a match; absent = always
  run: separate               # optional: separate | combined; overrides the repository depth for this agent
  model: strong               # optional: strong | cheap; absent = the repository's review model
  blocking: true              # optional, as for rule files: its findings may be MAJOR; absent = at most MINOR
  ---
  You review database migrations. Check locks taken on large tables, a rollback path, data loss ...
  ```

  A file without `kind: agent` is a rule file, as today. An agent's findings carry `agent: <name>`.
- **Trust.** An agent file is instructions, not data: whoever can merge to the target branch can steer the reviewer.
  That is the same trust as `.codespire` rules with `blocking`, and higher than none, so it is said in docs/SECURITY.md.
  An agent file cannot lift a severity above the 4b cap rules (enforced on the `agent` tag; in a combined call the tag
  is model text, so a mis-tagged finding can escape the cap; a separate run tags in code and is strict): a repository agent's finding is at most MINOR, or
  MAJOR with `blocking: true`, never BLOCKER; only the built-in security and correctness agents may give BLOCKER.
- **Validation.** A malformed header, a duplicate name or an unknown `run`/`model` value is one line in the summary's
  "Agents" note, and that file is skipped (not run as anything).
- **Cap.** At most `review.max-agents` agents run per review (Settings → General, default 8, built-ins included).
  Agents over the cap are named in the summary and not run; repository agents are dropped in name order after the
  built-ins.

### 2. Depth and the run setting

- **Repository depth** (Settings → Repositories → Review, one of):
  - **Economy** (default): every selected agent in **one** call or run, as today. Repository agents' text is added
    to the single prompt as extra lenses.
  - **Standard:** the four built-ins in one call or run; each repository agent separately.
  - **Thorough:** every selected agent separately.
- **Agent override.** An agent file's `run:` wins over the repository depth for that agent (operator decision
  2026-12-05): `run: separate` runs it alone even under Economy; `run: combined` keeps it in the combined call even
  under Thorough.
- **The cost guard wins over both** (my call, below): when a review's estimate exceeds the repository's
  `max review cost`, agents are folded into the combined call, cheapest saving first, until it fits, and the summary
  says which.

### 3. Run modes

- **Separate runs.**
  - API: one paid call per separate agent, plus one for the combined group if it is not empty.
  - Harness: one read-only review run per separate agent (kind `REVIEW`, as today, with `agent` on the run), plus one
    for the combined group.
  - API calls start in parallel. Harness runs of one review go through the existing review lane
    (`cs.review-runs`, `SPIRE_RUN_REVIEW_CONCURRENCY`) like any run, queued, never all at once, so one review cannot
    take the lane from others. Each is charged under its own call ref (`<slot>|REVIEW|<agent>`), so the cost card lists
    each agent.
- **Helpers inside one run (harness only).** One run; its prompt lists the agents that would run separately as
  helpers to start, each with its instructions, and asks the run to merge their findings, each tagged with its agent.
  One charge, as a run is today. Offered per harness only after a spike proves the harness starts sub-agents under
  the product's locked switches and the model proxy; until then the setting is shown disabled with the reason.
- **Setting.** Settings → Repositories → Review: "Agents run as" = `Separate runs` | `Helpers in one run`; the second
  is offered only when "Review with" is a harness that supports it.

### 4. Selection and inputs per agent

- An agent whose `paths` match no changed file is not run (and not charged).
- A separate agent gets the **diff slice** of its matched files only (the whole diff when it has no `paths`), the
  context, the rule files that apply to that slice, and its own instructions.
- **Prompt order for caching:** the shared part first (persona, context, rules, diff), the agent's own text last, so a
  provider's prompt cache serves the shared prefix to every agent of the review. Where a provider needs an explicit
  cache marker (Anthropic), the API adapter sets it on the shared prefix.

### 5. Merge

- All agents' findings are merged in the worker before anything is stored or posted:
  - **Dedupe:** two findings on the same file whose ranges overlap or lie within 3 lines are one finding, whatever
    their category (security and correctness often label one defect differently); the higher severity, its category,
    the longer scenario and both agent names are kept.
  - Then the existing steps run once on the merged list: the 4b severity cap, the 7a scenario rule, the 3 scope bound
    on re-reviews, and the 7c verify call (API) — the harness self-check (7b) runs inside each run.
- The summary gets an "Agents" note: which agents ran, which were skipped (no matching path, over the cap, folded by
  the cost guard, malformed) and each one's finding count.

### 6. When an agent fails

- An agent call or run can fail while others finish: a resting seat, a refused dispatch, a cap reached partway, an
  answer over the size cap, a lost call past its deadline.
- **Repository setting "When an agent fails"** (operator decision 2026-12-05), one of:
  - **Post what finished** (default, my call): the merged findings of the agents that finished are posted, the
    "Agents" note names each failed agent and why, and the review never approves or labels approved, as a review of
    a cut diff does today.
  - **Fail the review**: nothing is posted; the review ends failed with the failed agents named, and a Re-run runs
    it again.
- Either way every finished paid call is charged, and a failed call that was paid is charged.
- In helper mode the run is one unit: a failed run fails as a run does today; a helper the run reports as not done is
  treated as a failed agent.

### 7. Re-reviews

- **One reconcile, before the agents.** On a re-review the prior findings are judged once, as today: on the API path
  the RECONCILE call runs first (inside the first command, ADR-019), on a harness the combined group's run is the
  RECONCILE run, or a RECONCILE run of its own when every agent runs separately. Agents then report only new findings.
  So prior findings need no owning agent, and a renamed or removed agent file changes nothing for them.
- A later head runs only the agents whose matched files changed since the last reviewed head (from the inter-head diff
  the scope bound already computes).

### 8. Cost

- **Estimate** before dispatch: input tokens per agent (slice + shared prefix, the cached part priced at the catalog's
  cache-read rate when known) times the model's price.
- **Max review cost** (per repository, optional, default none): the guard in §2. API path only: a harness run's use
  cannot be known before it runs, and a seat's limit is time, not money. The estimate includes the 7c verify call. When
  even Economy is over the limit, the review runs as Economy and the summary says the limit was exceeded; refusing a
  review stays the spend gate's job.
- **Model per agent:** `strong` = the repository's review model; `cheap` = a second "cheap review model" setting
  beside it (absent = the review model). Both priced from the catalog.
- The spend gate and caps count each agent call as a call, as any review call.

### 9. Configuration summary

| Where | Setting | Values | Default |
|---|---|---|---|
| Repository | Review depth | Economy, Standard, Thorough | Economy |
| Repository | Agents run as (harness only) | Separate runs, Helpers in one run | Separate runs |
| Repository | When an agent fails | Post what finished, Fail the review | Post what finished |
| Repository | Max review cost | money or none | none |
| Repository | Cheap review model | a catalog model or none | none |
| General | Max agents per review | 1–20 | 8 |
| Agent file | `run` | separate, combined | the depth's |
| Agent file | `model` | strong, cheap | strong |

## Increments

1. **Agent files and Economy.** Parse `kind: agent` files (target branch, validation, cap, `paths`), add their text as
   lenses in the single prompt, tag findings with `agent`, the "Agents" summary note. *Worked if:* a repository agent
   for migrations on the evaluation set finds migration findings, and a repository with no agent files gets a
   byte-identical prompt to today.
2. **Separate runs on the API.** Depth setting, `run:` override, fan-out, per-agent slices, caching order, per-agent
   charges, merge and dedupe, then one 7c verify. *Worked if:* recall per class rises over the `7c` replay at Thorough,
   and the cost per review at Standard stays within 2x of Economy on the set.
3. **Separate runs on a harness.** One run per agent, merge in the finish step. *Worked if:* as 2, on the harness.
4. **Helpers in one run.** Spike first (Codex, then Claude Code, under the product switches and the model proxy), then
   the prompt and the setting. *Worked if:* the same recall as 3 at a lower cost per review.
5. **Cost guard, cheap model, re-review selection.**
6. **Retirement** (old increment 9): mole runs alone for two weeks with beaver in shadow.

## Left to the builder

- The header parser's library and the exact validation messages.
- How the orchestrator tracks a review's outstanding agent calls (a per-review fan-out row like the 7c hold, or
  counting events), as long as one lost call falls back like 7c's deadline.
- The dedupe tie-breaks beyond those stated.
- Settings → Repositories layout.

## Calls made in this design (not the operator's words)

- The four built-in lenses become agents and always exist; a repository cannot remove one.
- Economy is the default, so nothing changes for a repository that sets nothing.
- "Post what finished" is the default when an agent fails.
- The cost guard wins over an agent file's `run: separate`.
- Repository agents' findings follow the 4b cap (at most MAJOR with `blocking`); only built-in security and
  correctness may give BLOCKER.
- A malformed agent file is skipped, not run with defaults.
- Helper mode is shown disabled until a spike proves it per harness.
- Separate agents are charged per agent; helper mode is one charge.
- Dedupe within 3 lines, any category.
- One reconcile before the agents; prior findings have no owning agent.
- The cost guard is API-only and never refuses a review.
- A review's harness runs are queued on the review lane, not started at once.
- In a combined call the agent tag is model text, so the repository-agent severity cap is strict only in separate runs.
- Max 8 agents per review by default.

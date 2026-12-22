# AI providers: one key pool, key update, key budgets and seat usage

Status: built on branch `feat/ai-provider-keys`, not live-proven (docs/UNVERIFIED.md). The proxy default is
in artyomsv/code-spire#662, which merges first. Operator decisions 2026-12-20 to 2026-12-22.

## Why

The operator found three faults on Settings → Harness credentials and Settings → LLM:

1. A harness key cannot be updated. To rotate a key the operator adds a new member, switches the old one off
   and deletes it. The LLM page can update its key (`PUT /api/llm-providers/{id}`, a blank key keeps the old one).
2. A key is entered twice: once for the reviewer (`llm_provider.api_key`, one key, no rotation) and once for the
   harness pool (`harness_credential`, many keys, rotated). The same vendor account is two unrelated records.
3. Nothing shows how much a key may still spend, nor a seat's usage and reset on the credentials page.

## Decisions

| Question | Decision |
|---|---|
| May one key serve reviews and factory runs? | Yes. One pool per provider for everything (2026-12-20). |
| How do we know a key's credit? | We do not read the vendor. The operator sets a budget per key; the pool stops using the key when our ledger reaches it (2026-12-20). |
| When does a budget start again? | On a reset day of the month, per key, default day 1, UTC (2026-12-22). |
| Vendor admin keys for live usage | Not in this design. Both vendors offer cost per API key with an admin key (below); it is a possible later step. |

### Why sharing is now acceptable

V52 split the keys because a harness key was handed to an agent with full shell access on an untrusted ticket.
Since harness reviews step 3 (2026-11-09) the agent gets a placeholder: the per-run model proxy
(`spire-model-proxy`) injects the real key, reaches only the declared model paths, and drops any response header
whose value holds the credential (`ResponseHeaders.copy`). With the proxy on, the agent never holds the key and
cannot leak it. ADR-031 and the V52 reasoning get an amendment that says this.

**The condition:** the proxy must be on for every run that uses a shared key. The Helm chart sets
`SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL`. Docker and Compose default to `REVIEWS`
(`deploy/compose.yml`, `deploy/compose.ghcr.yml`, `spire-run-worker/src/main/resources/application.yml`), which
still gives a build's agent the real key. This design:

- changes the Docker and Compose default to `ALL`;
- refuses, as `credential_proxy_required`, every run paid with an API key whose agent would hold that key: the mode is
  `OFF` or `REVIEWS`, the egress proxy is off, or the harness declares no credential route. A seat's run is not
  refused: a seat is not a shared key.

**What `ALL` breaks on Docker today, and must not.** A Docker agent beside a model proxy reaches that proxy alone. The
Docker arm refuses the internet settings List and Open there (`agent_internet_needs_unproxied_docker`), and a build
with no setting could no longer download a package, which it can today through the egress proxy in `report` mode. So
the Docker arm first gets the web proxy the Kubernetes arm has (`RunUnitSpec.web`), and on Docker a build with no
setting keeps what it has: every host under `report`, the harness's own hosts only under `enforce`.

## The model

| Entity | Holds | Today |
|---|---|---|
| Provider | name, vendor type, base URL | `llm_provider` minus its key |
| Key | provider, label, secret (Tink, AAD = key id), on/off, rotation state, budget, reset day, key changed at | `harness_credential` rows with `auth_mode = 'API_KEY'`, plus each `llm_provider.api_key` |
| Seat | Codex subscription | `harness_credential` rows with `auth_mode = 'SUBSCRIPTION'`, unchanged |

A key belongs to exactly one provider. The base URL lives on the provider; two keys with different base URLs are
two providers. **The table stays `harness_credential`**, with a `provider_id`: `factory_run`, `harness_sign_in` and
`llm_charge.credential_ref` already point at its ids, and seats live there.

### One pool

- A review on the API path takes a key of **its provider** when the orchestrator brokers the `LlmCredential`
  (`WorkerLlmCredentials`, ADR-018). A harness review or a factory run takes a key of **its harness's vendor**, from
  every switched-on provider of that vendor, as today. Both use one selector: enabled, not rejected, not rate-limited,
  under budget, provider switched on, accepted at the provider's address of now, ordered by `exhausted_at NULLS FIRST, last_used_at NULLS FIRST`.
- **A harness takes keys only from a provider at the vendor's own address.** A harness never reads the base URL: it
  always calls the vendor's host. A key for an OpenAI-compatible gateway must not go to OpenAI, and must not be marked
  rejected because OpenAI refuses it. Such a key pays reviews on the API path only.
- **One key for each review round.** The key is recorded in `review_key_use` under the review and the round's slot
  (`CallRefs.reviewSlot`, or `followUpSlot` for a reply). The review, reconcile and verify calls of a round use it. If the
  key stops being usable, the next call takes another. So the record cannot say who paid: the command carries the key's
  id, the answer names it, and that id goes to `llm_charge.credential_ref`.
- **A refused key leaves the pool.** The review worker does not say that a vendor refused an LLM key. When a review
  fails in `generate`, the orchestrator checks the key it used with `LlmKeyValidator.check` and marks it rejected only
  when the vendor refuses it. Without this a dead key would fail every second review of a two-key provider.
- **A stored key is bound to the address it was accepted at** (amended 2026-12-22, after review). The first design let a
  key follow its provider and showed a hint. The next review could then send a vendor's key to a gateway. Now each key
  keeps its accepted address, compared with `provider_base_url`. After a change its keys wait until a Check passes at the
  new address, a new secret is saved, or the address is set back. Only waiting keys left: `key_address_changed`.
- An API key's 429 still does not rest the key (operator decision B, 2026-12-02).
- A provider with no usable key refuses the review (`refused`). It never falls back to another provider.

### Update a key

`PUT /api/llm-providers/{providerId}/keys/{keyId}` with `label`, `apiKey`, `budgetMillicents`, `budgetResetDay`.
Switch on, switch off and delete stay their own actions.

- A blank `apiKey` keeps the stored secret.
- A new secret is checked first with `LlmKeyValidator.ping`, as the LLM page does on create and update. When the
  provider's address changes during that check, the answer is 409 and nothing is stored.
- A new secret that passed, and a passing Check, clears `rejected_at` and `rate_limited_until`. Only a new secret sets
  `key_changed_at` and counts up `secret_version`: a Check changes no secret. A run keeps the version it was given, and
  its refusal counts only while the key still has that version, and once for each run.
- The id does not change, so `factory_run.harness_credential_id` and `llm_charge.credential_ref` keep pointing at
  it. `key_changed_at` tells which secret paid for an older charge.
- A run already started keeps the secret it was given; the next run gets the new one.

## Key budgets

### Rules

- `budget_millicents`: optional. Null means no budget.
- `budget_reset_day`: 1 to 31, default 1. In a shorter month the reset is the month's last day. Midnight UTC.
- Spent = `SUM(llm_charge.cost_millicents) WHERE credential_ref = key id AND priced_at >= the last reset`.
  Same rules as `SpendWindow`: no `archived_at` filter (archiving must not return budget), seat charges never
  count.
- Spent ≥ budget: the selector skips the key. The row shows "Budget reached, resets on <date>".
- Raising the budget, or the reset passing, returns the key at once. Nothing has to clear it.
- A seat has no budget: its charges are an asserted zero.

### Edges

- **Overrun.** A charge posts after the call, so a run that starts under budget can end over it. The key stops
  for the next run. A run is never cut in the middle. The overrun is at most one run's or one review's cost per
  concurrent use; the page shows spent above budget as it is.
- **All keys of a provider at budget.** The review is `refused` and the run is refused, with the reason
  `key_budget_reached` and the next reset time. When only the verify step is left, the review is paid for already, so it
  is posted unverified with that reason. A new attention row, `KEY_BUDGET_REACHED`, names the provider.
  There is no automatic restart: a refusal is never scheduled (ADR-016), and a reset can be weeks away. Raise the
  budget, then use Re-run.
- **Unknown price.** A charge with a null cost adds nothing to spent. The deployment call cap (`caps.calls`) still
  bounds it, as ADR-023 already relies on.
- **Spend outside Code Spire.** Not seen. The page says "Spent by this app".
- **Concurrent selection.** Two selections at once can both see a key just under budget. Accepted: the result is
  one more overrun of the kind above, never a key used after its budget was seen reached.

## Seat usage on the page

The model proxy already records a seat's `x-codex-*` numbers (`LimitLine`), measured live on 2026-12-14
(artyomsv/spire-test#122), and the dashboard shows them (`DashboardLimits.tsx`, `seatWindows.ts`). Each seat row
on the Harnesses tab shows the same windows: "5 h window 40 %, resets in 2 h 05 m", with "as of <time>". Credits and any
other number the vendor sends are under "other values", as raw numbers: their unit is not known. The numbers change only when a run calls the model.

## The page

Settings → AI providers replaces Settings → LLM and Settings → Harness credentials. Old routes redirect.

1. **Providers and keys.** One card per provider: type, base URL, default marker. Under it, its keys: label, state
   (available, switched off, rejected, address changed, rate-limited, budget reached), spent this period of budget, reset date, last
   used. Actions: Add key, Edit, Check, Switch off or on, Delete, Clear rejection.
2. **Models.** The current models tabs, unchanged.
3. **Harnesses.** Subscription seats with their usage windows, and the seat sign-in. No harness images: they come from the
   deployment's settings and nothing on this page could change them (amended while building).

No screen switches a provider on or off. Its keys have that switch, and a second one beside it would only hide which one
stopped the reviews. The API still can (`PUT /api/llm-providers/{id}`, `enabled`), and the card then says so.

Every read goes through React Query and keys declared in `api.ts`, as the settings batches do today.

## Data move

**In SQL (V159), before the orchestrator serves:** add the new columns to `harness_credential`; link every live API key
to the switched-on `llm_provider` with the same type and base URL (a trailing slash ignored; the default first, then the
oldest); create a switched-on, non-default provider for each type and base URL that has none, named after its first
key's label.

**At startup, because a secret must be decrypted:** under an advisory lock, each `llm_provider.api_key` becomes a key
of that provider and the column is emptied. A key whose secret the provider already holds is not added twice. A secret
that cannot be decrypted is left where it is and logged by provider name; that provider then has no key and its reviews
are refused with that reason. It does not stop the orchestrator: one bad row must not stop every review.

`llm_provider.api_key` stays as an empty column; a later release drops it.

Upgrade: take a backup, stop **every** orchestrator (an old one reads the column this empties), start the new
one, then roll the run workers. No rollback without the backup. Recorded in docs/HISTORY.md.

## Not in this design

- Vendor admin keys for live cost. Anthropic: `GET /v1/organizations/analytics/cost`, Console Admin key or
  `org:admin` token, grouped by `api_key_id`, refreshed within about 4 h and up to 24 h, `amount` before
  credits; no balance endpoint. OpenAI: `GET /v1/organization/costs`, organization Admin key with Usage API read,
  grouped by `api_key_id`, daily buckets; no balance endpoint. Either could later replace our ledger as the source
  of "spent", optionally per provider.
- A budget per provider or per deployment beyond the existing `caps.spend-millicents`.
- A request-side scan in the model proxy for the key. With `ALL` the agent never holds the key; a scan is defence
  in depth and can be added separately.

## Success checks

- Updating a key's secret on the page keeps its id, clears a rejection, and the next run uses the new secret.
- One key paid an API review and a factory run; both charges carry its `credential_ref`.
- A key at budget is skipped; with every key at budget a review is `refused` with `key_budget_reached`; after the
  reset day it is used again with no operator step.
- A Docker build with mode `REVIEWS` set by hand is refused `credential_proxy_required` when an API key pays.
- A Docker build under `ALL` with no internet setting still downloads a package.
- A seat row shows its windows and reset time.
- Each new guard is mutation-checked.

## Build order

In the plan: docs/superpowers/plans/2026-12-22-ai-providers-shared-keys.md.

# Software Factory — The Execution Layer

Which agent harness runs, under whose credential, inside which image, on which runtime. This is the
part of the design most constrained by things outside the codebase — vendor terms, software licences
and enterprise policy — so it is written as findings first and decisions second.

---

## 1. Two legal surfaces, not one

Confusing these is the single easiest mistake in this area.

| | **Harness software licence**<br>*may we run and ship this program?* | **Model provider terms**<br>*may this credential run unattended?* |
|---|---|---|
| **Codex CLI** | Apache-2.0 | OpenAI's — it is OpenAI's client for OpenAI's service |
| **Claude Code** | **none published** | Anthropic's — same reason |
| **pi** | MIT | **none of its own** |
| **opencode** | MIT | **none of its own** |
| **OpenHands** | MIT | **none of its own** |
| **Gemini CLI** | Apache-2.0 | Google's |
| **Goose** | Apache-2.0 | **none of its own** |

`pi`, `opencode`, `OpenHands` and `Goose` are empty harnesses pointed at somebody else's model API.
They have no service behind them, so there are no "pi terms" — the terms that apply are whichever
provider credential is put into them. Codex CLI and Claude Code carry both surfaces because each is
a vendor's own client for that vendor's own service.

## 2. Vendor terms, quoted (retrieved 2026-09-01)

Terms for automated use **changed twice during 2026**. Every finding below carries its retrieval
date and must be re-checked before the corresponding arm ships.

### Anthropic — Consumer Terms of Service, effective 2025-10-08

Listed among prohibited uses, §3:

> "Except when you are accessing our Services via an Anthropic API Key or where we otherwise
> explicitly permit it, to access the Services through automated or non-human means, whether through
> a bot, script, or otherwise."

§2 adds: *"You may not share your Account login information, Anthropic API key, or Account
credentials with anyone else or make your Account available to anyone else."*

**Reading:** a Pro/Max subscription may not drive an agent unattended. The API-key carve-out is
written into the ban itself. This is also enforced server-side: since January 2026 subscription OAuth
tokens used outside first-party Claude Code are rejected.

### Anthropic — Claude Code legal and compliance (retrieved 2026-11-08)

https://code.claude.com/docs/en/legal-and-compliance forbids a third-party product to route requests through
Free, Pro, Max or Ultra credentials, or to collect, store or intermediate claude.ai credentials or session tokens.

**What ships (harness reviews 3b, ADR-050 "Step 3b"):** Claude Code reviews pull requests only, behind the per-run
model proxy, paid with an Anthropic API key (key kind `anthropic`). Builds and fixes on it are refused
`harness_reviews_only`; a Claude subscription is refused `subscription_not_allowed` at every door, never swapped
for a key. The subscription branch stays in code for history only:

> NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
> through a Claude subscription or to hold claude.ai tokens:
> https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

### Anthropic — Commercial Terms of Service, effective 2025-06-17

§A.1:

> "Subject to these Terms, Anthropic gives Customer permission to use the Services, including to
> power products and services Customer makes available to its own customers and end users."

§D.4 (Use Restrictions):

> "Customer may not and must not attempt to (a) access the Services to build a competing product or
> service, including to train competing AI models or **resell the Services** except as expressly
> approved by Anthropic…"

§D.5: *"Customer is responsible for all activity under its account."*

**Reading:** no automation prohibition at all, and explicit permission to power products for one's
own end users. §D.4's resale clause is the reason bring-your-own-key is a **licence requirement**,
not merely a cost preference — see ADR-031.

### OpenAI — Services Agreement, effective 2026-01-01

§3.1 forbids sharing or reselling account access. §3.3 restricts unlawful use, third-party rights
violations, reverse engineering and using Output to develop competing models. **There is no
automation clause.** The consumer Terms of Use prohibit only *"Automatically or programmatically
extracting data or Output"* — scraping, not agentic use.

### OpenAI — Codex documentation

> "Use API key authentication for programmatic Codex CLI workflows, such as CI/CD jobs."

`printenv OPENAI_API_KEY | codex login --with-api-key`; enterprise workspace automation uses
`CODEX_ACCESS_TOKEN` with `codex login --with-access-token`.

> **The documented invocation does not match the shipped CLI.** `--ask-for-approval` **does not
> exist** in `codex-cli 0.152.0` — verified against the binary, 2026-09-01. The real flags are
> `-s/--sandbox` (`read-only | workspace-write | danger-full-access`), `--approve-for-me`,
> `--dangerously-bypass-approvals-and-sandbox`, `-C/--cd`, `--add-dir`, `--json`,
> `--skip-git-repo-check`, `-o/--output-last-message`, `--output-schema`, `--ephemeral`,
> `--ignore-user-config`, `--oss`, `--local-provider`.
>
> The unattended shape this design uses is
> `codex exec --json --sandbox danger-full-access --skip-git-repo-check -C <dir> "<prompt>"` — §5.1
> explains why the sandbox mode is what it is.

### OpenAI — Service Terms

> "Output generated by code generation features of our Services, including OpenAI Codex, may be
> subject to third party licenses, including, without limitation, open source licenses."

**Reading:** a factory merges generated code at volume. Licence provenance is therefore a real
pipeline concern, not a footnote — NFR-F10.

### Where the record is thin

No OpenAI document was found that **affirmatively permits** using a ChatGPT subscription for
unattended automation. It is not prohibited in writing, and OpenAI's own documentation steers to API
keys.

**The gap was closed by asking the vendor.** The operator raised the question with **OpenAI support**
and was told the use is permitted (recorded 2026-09-01, ADR-031). So the position is: the published
terms leave it open, and the vendor's own support answer settles it for this deployment.

Two things follow, and both are ordinary rather than alarming. The confirmation is a **support
answer, not a term** — the ticket in the operator's OpenAI support history is the artifact if it is
ever questioned, and its reference was not captured at the time. And a support answer can be
superseded the way a term can, which is why the harness stays a registry row (ADR-030) and every arm
also works on an API key: if the position moves, an operator changes a credential, not a product.

## 3. Credentials

### 3.1 The pool

A single credential is not enough: a subscription has windowed quota, and an API key has rate limits.
The unit is a **pool** with per-member state — the same shape as the existing per-host circuit
breaker, keyed by credential instead of host.

```
available ──429 / window exhausted──► rate_limited(until) ──expiry──► available
          ──401───────────────────► rejected      (operator action required)
          ──operator────────────────► disabled
          ──budget spent────────────► skipped until the reset day, or until the budget is raised (API keys only)
```

Since V159 the pool's API keys pay for reviews on the API path too, and each belongs to an AI provider. A harness takes a
key only from a provider at the vendor's own address (ADR-031, amended 2026-12-22).

> **The rate-limit arrow is DESIGN, not delivered behaviour, and the 401 arrow is delivered for
> model-proxied units only.** Nothing in the shipped pipeline emits a distinct rate limit. In a unit
> whose credential sits in a model proxy (every unit under the default
> `SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL`), a failed run whose model proxy saw
> a 401 on a model call path (`/v1/responses`, `/backend-api/codex/responses`, `/v1/messages`) fails as
> `CREDENTIAL_REJECTED`, and `RunCredentialFeedback` marks the pool member rejected; a 403 is not a
> rejection and marks nothing. In an unproxied unit (a seat's only, since an API key is refused there) nothing emits a
> credential refusal: a refused key arrives as `MODEL_UNAVAILABLE`, which the feedback rule deliberately
> ignores rather than resting a good key on every provider blip. So the rate-limit arrow, and the 401
> arrow for unproxied units, are taken by an operator today, through
> `POST /api/harness-credentials/{id}/rest` and `/clear-rejection`. `spire-arch`'s
> `CredentialRefusalHasNoProducerTest` was deleted with the first producer. The worker half is proven by
> `RunLauncherModelProxyTest`, the orchestrator half (marking the member) by `RunResultSagaTest`; live runs
> produced it on a refused OpenAI key (harness reviews step 3, #99) and a refused Anthropic key (3b, #105). See
> `docs/UNVERIFIED.md` §A1–A2 for what evidence would close the rest.

Four rules:

1. **Rotation's charge identity depends on what was rotated, and the two cases are opposite.**
   An earlier draft said flatly that "a rotated retry is the same logical call and must reuse its
   charge identity". That is right for one **call** refused with 429 and never billed, and wrong for a
   **run**.

   | Rotated unit | Charge identity | Why |
   |---|---|---|
   | one model call, refused and unbilled | **shared** — same `call_ref` | nothing was delivered; a new identity would inflate spend |
   | a run restarted after mid-run exhaustion | **new** — its own `call_ref` per attempt | on a metered arm everything the first attempt consumed *was* delivered and billed; sharing under-records real vendor spend |

   The second is the mirror image of the double-charge the review round of ADR-023 fixed, and it is
   the distinction `ReviewRuns` exists to keep straight: silently-lost money and silently-inflated
   money are different bugs and need opposite treatment.

   **Mid-run exhaustion on a resume-less harness is a classified run failure, not a transparent
   rotation.** Codex declares `resume: no`, so there is nothing to resume — the run restarts from
   scratch, and pretending otherwise would hide both the lost work and the spend.
2. **Exhaustion is a fact, not a failure.** `ALL_CREDENTIALS_EXHAUSTED` is a first-class refusal with
   its own status and an attention row naming **when capacity returns** — the same shape as
   `CAP_REACHED`. Not a crash, not a retry storm.
3. **Least-recently-exhausted, never round-robin.** Round-robin spreads load thinly across every
   member and burns all windows together, so capacity goes from full to zero with no warning.
4. **Token expiry is distinguishable from quota exhaustion.** They look alike at the HTTP layer and
   need opposite operator action.

### 3.2 What subscription auth breaks, and why that was foreseen

A subscription does not bill per token, so a subscription-authenticated run has **no price**. ADR-025
wrote this scenario down in advance:

> *"a money-denominated cap will be inert by design on an `UNMETERED` deployment, so the eventual cap
> needs a token- or call-count axis regardless of pricing mode"*

Consequences:

- Such a run charges `pricing_mode = UNMETERED` — an **asserted** zero, never a coerced one.
- `SpendGate`'s call-count axis becomes the live money control.
- A third axis joins the gate: **quota headroom**. "May this run start?" becomes "is there a
  credential with room?"

Arms that use the existing LLM provider registry — `pi`, `opencode` — remain fully **metered**, so an
operator can mix an unmetered bulk harness with a metered one where cost attribution matters.

### 3.3 Injection

Credentials are injected into the sandbox at start, as a file or environment variable, and:

- never written into an image layer,
- never present in a `docker inspect`-visible field where avoidable,
- redacted from every event, artefact and transcript before it leaves the worker,
- scoped to the single run, and revoked or rotated on the pool's schedule, not the run's.

Codex subscription auth is an `auth.json` blob obtained once by an interactive login. The operator
performs that login; Code Spire stores the result in the **existing** encrypted registry (Tink
AES-256-GCM with AAD binding) and injects a copy per run. It expires, so the pool needs a refresh
path.

**A model-proxied unit's agent holds no credential at all** (harness reviews step 3, ADR-050). Under
`SPIRE_RUN_CREDENTIAL_PROXY_MODE` `REVIEWS` (review-lane units only) or `ALL` (the default: factory
builds too), the harness adapter is handed placeholder values and points its model client at
`http://spire-model:8080`, a per-run model proxy (`spire-model-proxy`) on the unit's own network. For
Codex that is a custom provider and, on a seat, a generated placeholder `auth.json`. The model proxy
holds the real credential (an API key, or only a seat's access token and account id, never its
`id_token` or the whole sign-in file), drops every credential header the agent sends, injects the real
one, lets through only the harness's declared model paths and reaches the vendor through the unit's
egress proxy. A run on an API key with no model proxy (the mode, egress `off`, or a harness with no declared
credential route) is refused, `credential_proxy_required`; a run on a seat is not. Codex and Claude Code
declare a route. The topology is in `RUN-TOPOLOGY.md` §6B.

### 3.4 The machine account's credential — one, not two

ADR-038 gives the factory a dedicated machine account. It needs to do two things: call the forge API
(open a pull request, read a branch) and push over HTTPS.

**Decision: one credential per (machine account, provider), with a capability flag for the forge that
one day splits them.** On all three shipped forges a single credential already covers both:

| Forge | Credential | Covers API | Covers git push |
|---|---|---|---|
| GitHub App | installation token | yes | yes — as `x-access-token` over HTTPS |
| GitHub PAT | fine-grained PAT | yes | yes |
| GitLab | PAT with `api` + `write_repository` | yes | yes |
| Bitbucket | API token / app password | yes | yes |

So a **separate push credential is reserved by this design and is not a field in any type** — it was
described here as "a declared capability" before M0 and no such capability was ever declared
(`HarnessCapabilities` and `RuntimeCapabilities` carry no such component; the name appears in these
documents and in zero Java files). The reservation still holds: a forge that splits the two later is
an adapter change, not a redesign. Adding the field is the work at that point.

Two rules that are not optional:

- **The push credential is never the review bot's.** That is the whole point of ADR-038; sharing it
  would restore the authority widening the separate account exists to avoid.
- **It is injected per run and redacted from every event.** Git writes credentials into `.git/config`
  and into remote URLs if you let it; the workspace layer uses an askpass helper or a credential
  header, never a URL-embedded token, because a URL-embedded token reaches the run event stream.

## 4. Agent images

### 4.1 The image is a contract, not a base

An enterprise on an approved golden base image cannot write `FROM spire-agent-codex`. So the shipped
images are **reference implementations of a published contract**, and any image may satisfy it.

| The image must | Why |
|---|---|
| have the harness binary on `PATH` under its declared name | the adapter builds argv |
| declare and run as a **non-root** UID | the sandbox boundary is real |
| contain `git` and a POSIX shell | branch, commit, push, run the repository's checks |
| honour `SPIRE_WORKSPACE` as the writable working directory | one path the runtime mounts |
| write the run event stream to the declared descriptor | events reach the store |
| honour `HTTPS_PROXY` / `NO_PROXY` and the CA-bundle variables | TLS interception is normal in these shops |
| exit non-zero on failure, and only then | the outcome is an exit code |
| contain no credential | credentials are injected |

**`spire agent-image verify <ref>` reports two classes, and says which is which.** An earlier draft
claimed it "boots any image and passes or fails it against that contract". Three clauses are not
boot-verifiable, and claiming otherwise would stamp violating images as verified — converting
*unknown* into *verified*, the failure shape this document set cites everywhere else.

| Clause | Class | Why |
|---|---|---|
| harness on `PATH`, non-root UID, `git` + shell, `SPIRE_WORKSPACE`, proxy/CA vars | **verified** | testable by booting the image with a stub command |
| writes the event stream to the declared descriptor | **declared** | that is *harness* behaviour; proving it needs a real invocation, a credential and a paid call — verifiable once a no-network stub-model mode exists |
| exits non-zero on failure, and only then | **declared** | a universal claim over all failures; a boot test can only sample it |
| contains no credential | **declared** | unfalsifiable by scanning |

Honest partial coverage is the point. A suite that reports what it did not check is a gate; one that
implies coverage it lacks is worse than none. This follows the house rule that a seam is not done
until a gate enforces it, and matches how the comparable wire protocols in this space prove an
implementation — with a conformance suite, not a grep.

### 4.2 Shipped images

```
spire-agent-base            git, CA certs, non-root user, workspace layout, run entrypoint
  ├─ spire-agent-codex      + Codex CLI      (Apache-2.0)
  ├─ spire-agent-pi         + pi             (MIT)
  ├─ spire-agent-opencode   + opencode       (MIT)
  └─ spire-agent-claude     + Claude Code    (installed at build, never redistributed)
```

One base with thin layers, not four independent images: four images means four places to patch a CVE
and four entrypoints that drift. This repository already carries two tech-debt entries named
*duplicated with no drift guard*, and two more of the same class — a per-service authorization guard,
and the SCM clients' copied redirect loop.

All images are digest-pinnable, signed, and published with an SBOM — because an enterprise mirrors
them into their own registry and runs them through an approval process before anything else can
happen.

### 4.3 The second dimension: the repository's toolchain

An agent that cannot run the repository's tests has no back-pressure, and back-pressure is what keeps
an autonomous run from drifting. So the sandbox needs the **project's** toolchain too — a JDK and
Gradle for one repository, a Python environment for another. No base image can carry every stack.

Resolution, and the guard:

```
per-run override  >  per-repository setting  >  harness default  >  built-in
```

The per-repository level selects from an **operator-defined allowlist**, never free text (ADR-036).
A repository-chosen image decides where the operator's credentials are injected; free text there
means anyone who can open a pull request can name an image and receive the model key, the git token
and the CA bundle on startup.

### 4.4 Sidecar injection — named and deferred

The alternative is injecting the harness into the customer's own image at run time via an init
container copying into a shared volume, the way major CI runners ship themselves. The customer image
would then carry only their toolchain and never rebuild when a harness updates.

It is the better end state and it is real work: Codex is a single Rust binary and injects cleanly,
but `pi`, `opencode` and Claude Code are Node-based and would need a bundled runtime shipped
alongside. **Deferred until repeated friction pays for it.** The image contract makes deferring safe,
because a customer who needs it today can build an image that passes the suite.

## 5. Runtime arms

| Arm | Isolation | Notes |
|---|---|---|
| **`docker`** (M0) | sibling container over the Docker socket | socket access is root-equivalent on the host — stated in `SECURITY.md`, narrowed by rootless Docker or Podman |
| **`kubernetes`** (M5) | two Pods and an anchor per run (ADR-052); reviews, specifications and plans, no builds yet | no socket, real `NetworkPolicy`, real limits, TTL cleanup; lands into the Helm/kustomize artefacts that already exist |

Egress is deny-by-default with an allowlist for the model endpoint, the git host and the package
registries the repository needs.

**What the Docker arm enforces today (harness reviews PR 2, 2026-11-01).** The agent container of a
build, held or read-only unit joins only the unit's own `--internal` network, gateway-isolated so the host
is unreachable through it too (Docker Engine 28.0 or later; an older engine refuses such units), and its one way out is a
per-run tinyproxy (`deploy/egress`) reached as `spire-egress:8888`, which chains to the corporate proxy
when one is set. `spire.run.egress.mode` picks the behaviour. `report`, the default, records every host
the agent asks for. `enforce` refuses every host the harness does not declare
(`HarnessAdapter.egressHosts`: Codex declares `api.openai.com` for an API key and `chatgpt.com` for a
seat, never `auth.openai.com`). `off` is the kill switch. The worker reads the proxy log between
salvage and interpretation (`RunRuntime.egressOf`), every result carries `egress`, and the orchestrator
stores it in `run_egress`. A refusal becomes `BLOCKED_EGRESS`, naming the host, only for a run that
failed anyway. init, the publisher, the verify check containers and the sign-in container keep the
default bridge. The allowlist is still global, and the per-repository, observation-seeded allowlist
§5.2 decides is not built yet. `RuntimeCapabilities.networkPolicy` stays `false` on Docker: this is a
per-unit proxy, not a policy the platform applies.

### 5.1 The inner sandbox does not work in a container — measured 2026-09-01

**Superseded finding.** An earlier probe measured **Landlock** (`landlock_create_ruleset` → ABI 7,
available under Docker's default seccomp) and concluded the inner sandbox would work. **That probe
tested the wrong primitive.** Codex ships **`bwrap` (bubblewrap)** in its vendor directory; its Linux
sandbox is bubblewrap-based, and Landlock's availability is irrelevant to it.

Measured against the vendored binary:

| Container configuration | `bwrap --unshare-all` |
|---|---|
| **default Docker** | ❌ `No permissions to create a new namespace` |
| `--security-opt seccomp=unconfined` | ✅ works |
| `seccomp=unconfined` + `--cap-add SYS_ADMIN` | ✅ works (SYS_ADMIN not required) |

**And Codex does not fail fast when its sandbox cannot work.** All three configurations started
normally and reached the network; the sandbox applies to model-generated shell commands, so a broken
inner sandbox surfaces mid-run or not at all.

**Decision: keep the default seccomp profile and run with `--sandbox danger-full-access`.** Enabling
the inner sandbox costs the outer one — weakening the container to strengthen something nested inside
it — which is a bad trade when the container already confines writes by mounting only the workspace.
Leaving `workspace-write` set where bubblewrap cannot run is the worst of the three, because the
operator would believe in two boundaries and have one.

`danger-full-access` means *Codex adds no boundary of its own*, not *there is no boundary*. The
container therefore has to be genuinely restrictive: non-root, only the workspace writable, no Docker
socket, dropped capabilities.

Full evidence, and the run topology this produced, are in
[RUN-TOPOLOGY.md](./RUN-TOPOLOGY.md) (ADR-039).

### 5.2 Egress: allowlist by observation, and `unverified` is the honest failure

"The package registries the repository needs" understates the problem. One Gradle or npm `verify` run
reaches plugin portals, CDNs and transitive registries, and an allowlist assembled by guessing turns
infrastructure noise into `unverified` results — spending FR-F20's honesty budget on the wrong thing.

**Decision:** the allowlist is **per repository and seeded by observation**. A repository's first runs
execute in a `report` mode that records every egress attempt without blocking; the operator promotes
that set to the repository's allowlist; subsequent runs enforce it. Adding a dependency later produces
a **blocked-egress failure cause**, not a mysterious build error — the operator sees the host that was
refused and decides.

Two properties this preserves. The model endpoint, the git host and the forge API are **always**
allowed, because a run cannot function without them and nothing is learned by discovering that. And
`report` mode is never the default for a repository that has an allowlist — a repository that has been
observed does not silently fall back to open egress.

A model-proxied unit (harness reviews step 3, `RUN-TOPOLOGY.md` §6B.1) always **enforces**, whatever the
global mode: its only outbound caller is the model proxy, whose hosts are the harness's declared ones, and
a host it calls outside them fails the run as blocked egress. The model proxy adds a narrower check of its
own, by path: a model path the harness does not declare is refused there and fails the run as
`BLOCKED_EGRESS`; its log names such a request `<refused>`, never its path.

## 6. Implementation order and why

1. **Codex** — Apache-2.0, non-interactive subcommand with NDJSON and honest exit codes, OS-level
   sandbox modes built in, network off by default, and OpenAI's own documented automation path.
2. **pi** — MIT, provider-agnostic through the existing registry, and the only arm with a
   bidirectional session mode, which is what makes **steer** implementable. Building it is what turns
   the seam from an assertion into a fact.
3. **opencode** — MIT, shaped like `pi`; its weaker default output stream may push it to `opencode
   serve`.
4. **Claude Code** — API key only, installed rather than shipped. Delivered for reviews only (harness reviews
   3b, `spire-harness-claude-code`, opt-in image `spire-agent-claude-code`); builds are not offered yet.

Others — Gemini CLI, OpenHands, Goose, Cline, Qwen Code — are recognised as viable arms and are not
scheduled. Each is an adapter plus a registry entry, which is exactly the cost the seam exists to
make small.

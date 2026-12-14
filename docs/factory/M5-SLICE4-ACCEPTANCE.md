# M5 slice 4 acceptance record: the whole review lane on Kubernetes

M5 slice 4, "the whole lane", has its live proof ([plan](../superpowers/plans/2026-12-14-m5-slice4-whole-lane.md),
[RUN-TOPOLOGY.md](RUN-TOPOLOGY.md) §6B.3). Every kind of harness review (first review, re-review, reply, fork) ran on
Kubernetes, with both harnesses. The Kubernetes arm needed no change for it.

The live checks ran on 2026-12-14, on the operator's machine, for PR artyomsv/code-spire#550.

- **Cluster:** kind v0.33.0, `kindest/node:v1.37.0`, Calico v3.31.0, one node, on Docker Desktop.
- **Run worker:** in the cluster, from the chart's templates, on master's image `sha-53a0228`. The branch changes no
  behaviour of the run worker's image but the text of a failed Codex run, which was found by this proof.
- **Unit images:** `spire-publisher`, `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228`,
  `spire-agent-codex:0.1.4`, `spire-agent-claude-code:0.2.10`, all from GHCR.
- **Rest of the stack:** the dev stack, as in [slice 3's record](M5-SLICE3-ACCEPTANCE.md).

## The live checks

Times are UTC. "Objects left" was read from the run namespace after each run.

| Check | What was done | Result |
|---|---|---|
| AC-8, first review | artyomsv/spire-test#132, Codex on a seat | one `REVIEW` run, 20:43:06 to 20:45:26; `CHANGES_REQUESTED` with every planted defect; one charge, cost 0; `chatgpt.com` only |
| AC-9, re-review | a commit that repairs one defect | one `RECONCILE` run; its inputs held `prior-findings.md` (6,459 bytes); the repaired thread got a reply and was resolved, the other five stayed open; one charge |
| AC-10, reply | a question in a finding's thread | one `FOLLOWUP` run with `thread.md`; one answer, 66 s after the question; one charge |
| A push during a reply | a reply run and a re-review run at once, then a commit | the re-review `CANCELLED` 10 s after the push; the reply finished and was posted; the new head was reviewed |
| AC-15, a fork | artyomsv/spire-test#106, Claude Code on an API key | one `RECONCILE` run, 50 s, posted; one charge of 3,330 millicents; `api.anthropic.com` only, and only `POST /v1/messages` |
| AC-15, a fork with mode `OFF` | the same pull request, `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF` on the worker | refused `fork_requires_credential_proxy`; no pod, Secret or ConfigMap was seen in 45 reads, one a second |
| A reply on Claude Code | two questions in one thread of artyomsv/spire-test#106 | the second was answered and charged exactly its reported usage; the first was lost, see below |
| AC-13, a refused key | a made-up key (`TEST-refused-key`), the real ones switched off | `CREDENTIAL_REJECTED` after 3 min 44 s and 11 model calls that answered 401; the key was marked; cost 0 |

Nothing of a unit was left after any run, except the anchor of the cancelled one, which the watchdog removed 4.5 minutes
later. That is the design.

## The checks in CI

- **AC-25, a harness the arm has never seen.** `NewHarnessOnKindIT` declares a harness in the run worker's test sources
  only, and runs it as a review unit on kind through the real launcher and unit builder. Its answer comes back. A 401 on
  the path it declared is `CREDENTIAL_REJECTED`; a 401 on another path is not. The 401 comes from a stub model proxy.
- **AC-24, another network plugin, the CI half.** The job "kubernetes arm, cilium" runs the same tests on kind with
  Cilium 1.20.5. Its first run failed two tests, both by the tests' own policies: they allowed a pod by `ipBlock`, which
  Cilium never matches for a pod of the same cluster. The arm's policies name pods by label and passed unchanged.
- **The guards.** One commit took out the model call paths, the Codex error text and the reply prompt's file rule: each turned
  its own tests red (run 49396945812), `NewHarnessOnKindIT` on Calico and on Cilium among them, and was reverted.

## The self-check on DOKS (AC-24, the live half)

On 2026-12-14 the run worker started on a DOKS cluster (Kubernetes 1.37.2, Cilium, three nodes), in two new namespaces
that were deleted after. Only its own part of the chart was installed (its Deployment, Role, run namespace with
`default-deny` and quota), beside a throwaway Postgres without a disk, on the images `sha-53a0228`. There was no broker, no
identity provider, no key and no repository: the self-check runs before the worker needs them.

| Check | Result |
|---|---|
| Start | the self-check passed at 21:44:14, 17 s after the first log line read; no probe pod was left |
| `default-deny` deleted, worker restarted | refused `default_deny_missing` at 21:44:33; the process stopped |
| Clean up | both namespaces deleted; the list of namespaces, cluster roles, bindings, CRDs and volumes was as before |

No review ran on DOKS.

## What the proof found

- **OpenAI refuses this account's API key for Codex.** The answer is a 400 with the code
  `codex_byok_restricted_by_api_credit_promo`: an organization with the monthly API credits benefit may not use Codex on
  a key. The run said only "exit 1, no output". It now also names the error Codex reported (`CodexOutcomes`). The check
  planned on a Codex key ran on the seat, and Claude Code covered the API key.
- **A reply that is said and not written is lost.** The first Claude Code reply gave a right answer in its last message and
  wrote no file, so the run ended `ARTIFACT_MISSING` and nothing was posted. The reply prompt now says that only the file
  is posted. One run in two is no measure: the effect of the new line is not known.

## What this proof does not cover

- A review on DOKS.
- A first review on an API key on this cluster (slices 1 and 2 ran one), and a first review on Claude Code.
- GitLab and Bitbucket forks, arm64, log rotation in a long run, two run workers, a seat signed in inside a cluster.

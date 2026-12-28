# CI/CD and packaging — analysis and plan

> **Status: delivered 2026-08-05.** Nine workflows, four published images, and a `deploy/` tree
> covering Compose, Helm and kustomize from one source of truth. The design is
> `docs/superpowers/specs/2026-08-05-cicd-and-packaging-design.md`; the build order is
> `docs/superpowers/plans/2026-08-05-cicd-and-packaging.md`.
>
> The analysis below is kept as written, because most of it held. Where reality disagreed it is marked
> **[delivered]** rather than quietly edited — §6's ordering argument in particular turned out to be
> only half the story: D10 did not merely *gate* this work, it **added scope to it**, and the biggest
> single piece of the delivery is a thing this document did not anticipate at all.

Scope: GitHub Actions to verify the work, and installation manifests covering local Docker,
Kubernetes/kustomize, Helm/ArgoCD and (a decision on) Terraform, with images published to the GitHub
Container Registry as a public repository.

---

## 1. Starting point

**Historical.** Every row below was true on 2026-08-03 and none of it is true now: `.github/` holds
nine workflows, four production images publish to GHCR, and `deploy/` carries the Compose, Helm,
kustomize and rendered-manifest tree. Kept because "there was no CI at all" explains several later
decisions — notably why nothing here adopted a stricter quality gate at the same time as adding the
scanner that surfaced it.

| | State (2026-08-03) |
|---|---|
| `.github/` | **Does not exist.** There is no CI of any kind. Every "CI-shape" phrasing elsewhere in the docs means a *local* command (`./gradlew build`, `npm run test`, `tsc --noEmit`). |
| Images | **Dev-only.** `Dockerfile.dev` is a JDK 25 image that runs `gradlew quarkusDev` with source streamed in by `docker compose watch`. `spire-ui/Dockerfile.dev` is the Vite dev server. **No production image exists for anything.** |
| `docker-compose.yml` | Infrastructure only — Postgres (`34432`) and Redpanda (`34092`). |
| `docker-compose.dev.yml` | The four services in live-reload mode on `392xx`, plus JDWP, plus the opt-in Cloudflare tunnel profile. |
| Kubernetes / Helm / kustomize / Terraform | **None.** |
| Quarkus container-image extension | Not present in any `build.gradle.kts`. |

Four deployables to package: `spire-gateway`, `spire-orchestrator`, `spire-review-worker`
(Quarkus/JVM) and `spire-ui` (static assets behind a web server).

This is greenfield — there is nothing to migrate, only to build.

---

## 2. Prior art: `artyomsv/marauder`

A public Go project of the same author with a mature pipeline. **11 workflows** and a `deploy/`
tree. What is worth copying is not any individual workflow but the *derivation chain*:

```
deploy/helm/marauder/                ← single source of truth
   ├─→ deploy/kustomize/{base,overlays/*}   inflates the chart: helmCharts: + --enable-helm
   └─→ deploy/k8s/{simple-db,cnpg}/*.yaml   rendered plain YAML, via deploy/render-manifests.sh
                                             CI runs render-manifests.sh --check → drift fails
```

Helm users, kustomize users and "just `kubectl apply` a file" users all receive **the same
manifests**, and they cannot silently diverge — the drift check turns a discipline problem into a
build failure. This is the "unified configuration" requirement, already solved in a repo we own.

### Workflow split, by cost

| Workflow | Trigger | Role |
|---|---|---|
| `ci.yml` | every PR + push to main | Fast feedback, targets < 3 min. Tests, vet, lint, coverage. |
| `docker.yml` | main + tags | Builds every image and Trivy-scans it. **Does not push.** |
| `release.yml` | `v*` tag | Multi-arch buildx → GHCR, cosign keyless signing (OIDC), CycloneDX SBOM, build provenance, GitHub Release from the CHANGELOG section. |
| `helm.yml` | `deploy/**` paths | `helm lint` on both presets, `tests/render.sh`, **`render-manifests.sh --check`**, `kubeconform` (with the CRDs-catalog for third-party schemas), `kustomize build` of base + every overlay, and a kind-based install smoke test. |
| `codeql.yml`, `e2e.yml`, `nightly-build.yml`, `auto-release.yml`, `client-acceptance.yml`, `site.yml`, `dependabot-auto-merge.yml` | various | Everything heavyweight is kept **out** of the PR path so a typo fix is not blocked by a full compose-stack E2E. |

### Deployment presets

Two tiers, expressed as values files and matching overlays: `values-simple-db.yaml` (bundled
Postgres, for a homelab) and `values-cnpg.yaml` (CloudNativePG + Barman → S3, for a real cluster).
The same two-tier shape maps directly onto our needs.

### Two decisions marauder already made

- **Trivy is report-only** (`exit-code: '0'`, SARIF to the Security tab). Rationale recorded in the
  workflow: the residual HIGH/CRITICAL findings on a fully-patched image are language-stdlib CVEs
  fixed only in unreleased toolchain versions — an advisory treadmill no bump can clear. Fixable
  module/OS CVEs are bumped promptly and triaged from the Security tab. Same reasoning will apply
  to a JVM base image.
- **Terraform: zero files.** Not an oversight — see §4.

---

## 3. Recommended shape for Code Spire

Copy the derivation chain verbatim. Adapt the rest.

### Images

Publish four to `ghcr.io/artyomsv/`:

```
spire-gateway   spire-orchestrator   spire-review-worker   spire-ui
```

**Use one parameterised multi-stage Dockerfile for the three Quarkus services**, plus a separate
static-serving image for the UI.

Rationale: `Dockerfile.dev` is *already* one shared image parameterised by compose (the `command`
picks the Gradle module), so this matches an in-repo precedent rather than inventing one. It also
keeps marauder's buildx / GHA-cache / Trivy / cosign / SBOM pipeline copyable almost verbatim.

**Rejected: `quarkus-container-image-jib`.** It is the idiomatic Quarkus route and would avoid a
Dockerfile entirely, but it moves image construction into Gradle and away from the buildx toolchain
that multi-arch, layer caching and scanning all assume. The coupling costs more than the Dockerfile
saves. Revisit only if Dockerfile maintenance becomes a real burden.

**Rejected: Quarkus native images.** Build time and the reflection-heavy dependency set (LangChain4j,
Jackson polymorphism, Flyway) make this a poor trade for a self-hosted service that is not
latency-sensitive at startup.

### Presets

| Preset | Postgres | Kafka | Intended for |
|---|---|---|---|
| `simple` | bundled, PVC | bundled single-node Redpanda | self-host / homelab / evaluation |
| `production` | external, or CloudNativePG | external, or Strimzi | a real cluster |

### Deliverables

```
deploy/
  docker-compose.yml            infra + services, built locally
  docker-compose.ghcr.yml       infra + services, pulled from GHCR   ← the "one command" install
  .env.example                  the config contract
  helm/spire/                   the chart: single source of truth
    values.yaml  values-simple.yaml  values-production.yaml
    tests/render.sh             render assertions
  kustomize/base/  kustomize/overlays/{simple,production}/
  k8s/{simple,production}/spire.yaml     rendered, drift-checked
  render-manifests.sh           the generator, with --check for CI
```

Workflows: `ci.yml`, `docker.yml`, `release.yml`, `manifests.yml`, `codeql.yml`, plus
`dependabot.yml` covering gradle, npm, github-actions and docker.

---

## 4. Terraform — recommendation: **do not build it**

Terraform provisions *infrastructure* (VPC, cluster, managed Postgres, managed Kafka). Helm and
kustomize deploy *the application*. They solve different problems, and only the second is a gap.

Against building it now:

- **No target is chosen.** Terraform is not portable across clouds in any useful sense — an EKS +
  RDS + MSK module shares almost nothing with an AKS or Hetzner one. Writing it means picking a
  cloud we have not picked.
- **It cannot be verified in CI.** Every other artifact here gets a real check (`helm lint`,
  `kubeconform`, `kustomize build`, a kind install smoke test). Terraform's equivalent needs live
  cloud credentials and real spend. It would be the one permanently-untested surface in the set.
- **Precedent.** marauder reached a mature pipeline without any.

Revisit when a specific managed target is actually chosen. Until then, Helm + kustomize answer "run
it on a cluster", which is the question people are asking.

---

## 5. Complications marauder does not have

These are where the work is, and where copying blindly would go wrong.

1. **The gateway's security boundary must survive into the chart.** The gateway holds a *separate*
   Tink keyset (`SPIRE_ENCRYPTION_WEBHOOK_KEYSET`, never the master) and a Postgres role scoped to
   its own schema, so a compromised internet-facing edge can verify signatures but cannot read the
   SCM/LLM token registry or the event store. In compose that is a few lines and an init script
   (`infra/postgres-init`). In Helm it is two Secrets and two database users, and flattening them
   into one Secret and one superuser would **fail nothing and break everything** — the design in
   SECURITY.md would silently cease to hold. Any chart work must treat this as a hard invariant,
   with a rendered-manifest assertion proving the two are distinct.
2. **Kafka.** marauder has no broker at all. Adding one roughly doubles the chart and forces the
   bundled-vs-external decision into the preset split.
3. **Three services, three Flyway-owned schemas**, all migrating at boot on first deploy. Quarkus
   runs Flyway itself so this is mostly self-managing, but the first-boot race deserves a look.
4. **JVM images are large** (~10× a Go binary) and `linux/arm64` via QEMU is slow. Expect release
   builds in the tens of minutes; keep them off the PR path.
5. **Testcontainers.** The split tests need Docker for Kafka + Postgres. GitHub-hosted `ubuntu-latest`
   provides it, but this is the slow part of the suite and argues for a fast/slow job split.
6. **JDK 25 toolchain vs daemon JVM.** Gradle's `test` task uses the toolchain, but Quarkus
   *packaging* runs on the daemon's JVM. With `JAVA_HOME` on an older JDK, every test passes and
   `build` then fails at packaging with `UnsupportedClassVersionError ... class file version 69.0`.
   CI must set JDK 25 via `actions/setup-java`. (Observed locally on 2026-08-03.)
7. **Licensing (ADR-021).** The four deployables are FSL-1.1-ALv2, not Apache-2.0. Publishing images
   publicly is permitted — FSL allows self-hosting, internal commercial use and redistribution; it
   forbids reselling as a competing hosted service. But the images must **carry** the licence (OCI
   `org.opencontainers.image.licenses` label plus the LICENSE in the image), and none of the
   surrounding copy may call the project open source.

---

## 6. Why this was parked

**Historical, and the ordering was right for a reason this section did not state.** D10 landed on
2026-08-03 and this work followed on 2026-08-05. See §8: authentication first was not merely politeness
about inviting strangers in — the packaging *depends* on D10's design, because the single origin the
cookie scoping needs is produced by an artifact this document did not know it had to build.

**D10 (OIDC) is still open: the dashboard and every REST and WebSocket endpoint are
unauthenticated.**

Publishing polished one-command install manifests to a public registry actively invites people to
run this on a reachable network. Today the honest instruction is "bind it to localhost", which is a
strange thing to ship a Helm chart and an Ingress template for. marauder ships Keycloak and an SSO
compose profile; Code Spire has nothing equivalent.

The pipeline is not what *causes* the exposure, and building it does not make the app less safe. But
the ordering is wrong: authentication first, then the packaging that invites strangers in. Hence
D10 first.

When this is picked up, regardless of D10's state:

- A prominent "do not expose this" warning belongs in the chart's `NOTES.txt`, the README, and every
  compose file.
- Tagging a `v1` should be gated on D10, even if CI and images land earlier.

---

## 7. Decisions, as taken

| Question | Decision |
|---|---|
| First-pass scope | **Everything** — nine workflows plus the full `deploy/` tree. |
| Terraform | **No**, per §4. Not overridden. |
| Bundled vs external Kafka as the `simple` default | **Bundled** single-node Redpanda, matching `docker-compose.yml`. Bundled Postgres and **Keycloak** too — the services refuse to boot without an issuer, so a preset aimed at evaluation that expected one already running would not install. |
| Testcontainers tests on the PR path | **Yes, as their own job.** The seam already existed on module boundaries: 13 modules run on a bare JVM, three deployables boot Dev Services. It lives in Gradle (`testFast` / `testServices`) rather than a workflow file, so it stays runnable locally and can be guarded — a module in neither tier would otherwise be tested by nothing while CI reported green. |
| Does `docker.yml` push? | **Yes, `:edge`** — reversing §2's marauder precedent. `e2e.yml` consumes GHCR images, so with releases as the only publisher the topology check could not run until after the release it exists to protect. |
| Release notes | **Auto-generated** from commits. No CHANGELOG file: this repo's commit discipline already reads as release notes, and a maintained file can fail a release by omission. |

## 8. What D10 added — the part §6 missed **[delivered]**

§6 argued that authentication should precede packaging. Correct, but incomplete: ADR-022's isolation
mechanism is a property of the **deployment topology**, not of the code.

Each service scopes its session cookie to its own URL path, and cookies scope by host **and** path — so
that only isolates anything while all four services answer on **one origin**. In dev, the Vite
dev-server proxy silently supplies that origin. A packaged run has no Vite.

So §3's "a separate static-serving image for the UI" is **wrong as written**. The dashboard image is a
**reverse proxy**, and its routing is a security control. Consequences:

- **`/webhooks` must route to the gateway.** Missing, an SCM delivery reaches the SPA fallback instead.
  Measured, not assumed: it answers **405** (nginx refuses POST to a static file), so the SCM sees a
  failure and retries — every delivery fails and no review ever starts, noisily rather than silently.
- **Upstreams must resolve at request time.** With a literal hostname nginx resolves while parsing and
  refuses to start, so the dashboard crash-loops whenever it starts before its siblings.
- **`X-Forwarded-Proto` must pass an upstream value through**, never be derived from `$scheme`. Behind a
  TLS-terminating Ingress that forwards over http, deriving it yields an `http://` redirect_uri and a
  cookie with no `Secure` — broken only behind TLS, where a plaintext compose check passes clean.
- **`proxy-address-forwarding` needs `trusted-proxies`**, per `D10-AUTH-PLAN.md`. And writing
  `${SPIRE_TRUSTED_PROXIES}` with no default does **not** enforce it: an `Optional` config value
  swallows an unresolvable expression, and the image was observed starting cleanly with the variable
  absent — forwarding on, nothing restricting it. It is now a startup refusal.
- **The dashboard must sit at the origin root.** Every redirect target in the services is `/` and the
  cookie paths are absolute, so there is no sub-path deployment.

§5's complications all held. §5.3's Flyway worry was **misdiagnosed**, though: three services own three
schemas with three independent history tables, so there is no cross-service race. The real first-boot
constraint is that the gateway cannot connect at all until its scoped role exists — a Helm hook-ordering
problem, now a pre-install Job.

## 9. Two gates that looked stronger than they were **[delivered]**

Both were caught by measuring rather than trusting, and both are the same shape as the
`ContractSchemaSnapshotTest` vacuity hole:

- **`helm lint` reports missing required values as WARNINGS and exits 0.** A lint gate would pass a
  chart that cannot install. It is now informational; `tests/render.sh` assertion 8 requires
  `helm template` to fail without its required values, mutation-verified by giving them defaults.
- **The repository is not Semgrep-clean** under `p/default + p/secrets` — 54 findings, two pre-existing
  and 45 the advice to pin actions to commit SHAs. Semgrep therefore reports rather than blocks, and the
  pinning decision is `techdebt/global/4-2`. The four findings this work introduced were fixed.

`tests/render.sh --self-test` exists for the same reason: four of its eight invariants are *negative*
("this value must be absent"), and a negative assertion passes trivially when a key is renamed.

---

## 10. The factory images join docker.yml (2026-11-14)

The four images above were the reviewer. The software factory added six more that an operator built by
hand (CLAUDE.md, "Build & run"), and a cluster deployment cannot: every image must come from a registry
([the design](superpowers/specs/2026-11-14-ghcr-factory-images-design.md)). `docker.yml` now builds and, on
master, scans and pushes `:edge` and `:sha-<short>` for all of them:

| Image | Job | How it builds | Visibility |
|---|---|---|---|
| `spire-run-worker` | `images` | The root Dockerfile, `SERVICE=run-worker`, like the other services | public |
| `spire-publisher`, `spire-model-proxy` | `images` | `:<module>:installDist` on JDK 25, then the module's Dockerfile | public |
| `spire-egress-proxy` | `images` | `deploy/egress/Dockerfile` | public |
| `spire-agent-codex` | `agents` | `deploy/agent/build-codex.sh`: two builds around `codex debug models` | public |
| `spire-agent-codex-java25` (2026-12-24) | `agents` | `deploy/agent/build-codex-java25.sh`: the same two builds, stage `java25` of the Codex Dockerfile | public |
| `spire-agent-claude-code` | `agents` | `deploy/agent/build-claude-code.sh` | public (operator decision 2026-11-15; removed on Anthropic's request) |

The agent images build through their scripts rather than `build-push-action`, so CI publishes the recipe an
operator runs and a vendor change to the catalogue command fails the build. They get no gha layer cache.
The PR path filter covers the agent and egress directories and the two Gradle modules, so a change to an
entrypoint or a launcher builds its image before merge. Every apk-based image gets `APK_UPGRADE_BUST`, and
`ApkUpgradeIsNotCachedTest` now fails when an upgrading Dockerfile is in no matrix.

`compose.ghcr.yml` defaults the unit images to the published ones at `SPIRE_VERSION`. The run worker pulls a
unit image only when its daemon lacks it (`DockerRunRuntime.ensureImage`), so a moving tag never updates on
its own: pin a release version or `sha-<short>`, or pull by hand on upgrade (`deploy/README.md`).

**Still open:** the Kubernetes deployment of the factory, in its own PR. The release half is §11.

---

## 11. The factory images join release.yml (2026-11-15)

[The design](superpowers/specs/2026-11-15-release-factory-images-design.md). `release.yml`'s `publish` matrix now
holds every image `docker.yml` publishes, ten in all, so a `v*` tag publishes each one as `:<version>` and
`:latest` for `linux/amd64,linux/arm64`, with provenance and an SBOM, cosign-signed keyless by digest, after the
same `gate` round-trip. An operator can now pin `SPIRE_VERSION=<version>` for every image `compose.ghcr.yml`
names; before, a version pinned the four reviewer images and left the factory on `sha-<short>`.

- **Same fields as `docker.yml`.** `apkUpgrade` sends `APK_UPGRADE_BUST=github.run_id` (the release sent none
  before, so it restored the upgrade layer `docker.yml` had cached); `gradleDist` runs `installDist` for the
  publisher and the model proxy first.
- **The agents' model catalogue.** A multi-arch push cannot run the image it builds, so the job first runs the
  image's own build script (`build-codex.sh`, `build-claude-code.sh`) on the runner's default builder, reads
  `dev.codespire.agent.models` back from that amd64 image, and passes it to the multi-arch build as
  `AGENT_MODELS`. The trim logic stays in the script; the step runs before `setup-buildx` so the image is loaded.
- **arm64, checked statically.** `eclipse-temurin:25-jre-alpine` (already released for arm64 by the four
  services), `alpine:3.20` and `node:22-trixie-slim` (bookworm until 2026-11-24) are multi-arch; `@openai/codex@0.156.1` and
  `@anthropic-ai/claude-code@2.1.319` each ship a `linux-arm64` optional dependency on npm. No arm64 image has
  been run.
- **The gate.** Its `.env` lacked `SPIRE_OIDC_RUN_WORKER_SECRET`, which `compose.ghcr.yml` requires with `:?`
  even for the profiled run worker (compose interpolates every service before filtering by profile), so `up`
  would refuse the file; the last dry run, 2026-08-05, predates that requirement. The gate now also runs
  `config -q` with `--profile factory`. It still starts only the reviewer stack.
- **Guards.** `ApkUpgradeIsNotCachedTest` reads both workflows' matrices, and
  `DockerWorkflowBuildsEveryImageTest.theReleasePublishesEveryImageDockerYmlPublishes` fails when the two
  publish different images or build one from different Dockerfiles.

**Dry run.** Actions → release → Run workflow (or `gh workflow run release.yml --ref <branch>`). It runs the gate,
builds all ten images for both architectures without pushing, installs cosign, and creates and deletes a draft
release. It proves the gate's `.env` and the factory profile interpolate, every image builds on arm64 under
QEMU, and both catalogue reads produce a value. It does not prove signing or a push: a dry run signs and pushes
nothing. Actions run 43657172281 on 2026-11-15 (a dry run on the PR branch, 45 minutes) succeeded. Since §13 the
dry run builds arm64 on an arm64 runner, not under QEMU.

**A failed image on a real tag.** Until §13 each job pushed `:<version>` and `:latest` as soon as its image was
built, so one failed image left the other nine published. Since §13 no image is tagged until every image has built
on both architectures (see there). Recover by re-running the failed jobs of the same tag run within 30 days, while
the digest artifacts last; after that, re-run all jobs. A version is usable only once its GitHub release exists.

## 12. Cutting a release (2026-12-16)

[The design](superpowers/specs/2026-12-16-changelog-fragments-and-whats-new-design.md). Every pull request that
changes shipped code adds a fragment under `changelog.d/` (its README holds the rules). A release turns them into
a version section of `CHANGELOG.md` and of `spire-ui/src/changelog/releases.json`, which the dashboard bundles
for its "What's new" dialog and its changelog page.

1. **Actions → release-pr → Run workflow**, version `X.Y.Z` (no `v`). It runs
   `node tools/changelog/changelog.mjs release X.Y.Z` on master, commits the two files and the deleted
   fragments on `release/vX.Y.Z`, and opens the pull request `Release X.Y.Z` with the section as its body.
2. Merge it once CI is green.
3. Push the tag on the merge commit: `git tag vX.Y.Z <merge-sha> && git push origin vX.Y.Z`. release.yml's
   gate runs `check-release X.Y.Z` before it builds anything and fails when the commit does not record X.Y.Z
   as its newest release. A pull request merged while the release pull request was open leaves its fragment
   in the merge commit: the check names it and passes, and that change is announced with the next release.
   The GitHub Release body is the version's section.

**The token.** GitHub starts no workflow for a push or a pull request made with a workflow's own
`GITHUB_TOKEN`, so release-pr uses the repository secret `RELEASE_PR_TOKEN`: a fine-grained personal access
token (Settings → Developer settings → Fine-grained tokens) with access to `artyomsv/code-spire` only, and
the repository permissions **Contents: Read and write** and **Pull requests: Read and write**. Store it under
Settings → Secrets and variables → Actions. When it expires the workflow fails at its first step with one
line naming the secret. `ReleasePrUsesItsOwnTokenTest` holds the workflow to it.

**Without the workflow.** The same command on a local branch from master, a commit of
`changelog.d CHANGELOG.md spire-ui/src/changelog/releases.json` (`git add -A --` those three), and a pull
request opened by hand. Then steps 2 and 3.

---

## 13. arm64 on arm64 runners (2026-12-20)

A release took about 40 minutes. The four Java images took 24 to 29 minutes each, because their Dockerfile runs
Gradle and arm64 ran under QEMU, about ten times slower (v0.3.1, Actions run 50614076664: the orchestrator's
arm64 dependency step took 1093 s and its arm64 compile 618 s; docker.yml builds the same image on amd64 in about
2.5 minutes). The other six images took up to 4 minutes, the gate 7.

- **Two legs per image.** `build-amd64` runs on `ubuntu-latest`, `build-arm64` on `ubuntu-24.04-arm` (free for
  public repositories). They share one matrix and one list of steps through YAML anchors (`&images`,
  `&build-steps`), so the matrix the guards read is still one `include:` list. No QEMU anywhere. Each leg runs the
  agent's catalogue script on its own architecture. The Dockerfiles are unchanged.
- **No tag before every leg.** A leg pushes its image by digest, untagged, and uploads the digest and the matrix
  size as an artifact (kept 30 days). One job, `github-release` ("tag, sign and release"), needs the gate and
  every leg and does the whole promotion under one lock, in this order:
  1. it refuses a tag whose GitHub release is already published: re-running all jobs of an old tag would rebuild
     its images under a version people pin. Release a new version instead;
  2. `tools/release/promote.sh promote` checks that every image has both digests, joins each pair into one index
     tagged `:<version>` (`docker buildx imagetools create`), checks the index holds amd64 and arm64, and signs
     every index with cosign;
  3. it packages the chart and publishes the GitHub release;
  4. `promote.sh latest` points `:latest` at each `:<version>` index, only when the version is now the highest
     published release. Re-running an older release never moves it back, and a tag that never produced a
     release does not hold it.

  A failed leg tags nothing. A failure before step 3 can leave some `:<version>` tags, unused until the GitHub
  release exists: re-run the job. Each registry write is tried three times. Moving `:latest` is one write per
  image and cannot be atomic: when one image cannot move, `promote.sh latest` points the images it already
  moved back at their previous index and fails. If step 4 fails, a re-run is refused by step 1, so move it by
  hand from a checkout with the run's digest artifacts and the published releases:
  `gh api --paginate repos/artyomsv/code-spire/releases --jq '.[] | select(.draft == false) | .tag_name' > published`,
  then `bash tools/release/promote.sh latest <digests-dir> <version> published`. It moves nothing when a newer
  release is published.
  `promote.sh --self-test` runs in every release and dry run, against stubs.
- **One lock per tag.** The job's concurrency group is `release-<tag>`: two runs of one tag never promote at
  once, and different versions never cancel each other's pending job. Two different versions promoting in the
  same minutes can still race on `:latest`; step 4 reads the releases again just before it moves anything. A
  dry run has a group of its own.
- **The gate runs beside the builds.** It waits up to five minutes by the clock for docker.yml's push run of the
  full tagged SHA, pulls its four `:sha-<short>` images, and reuses them only when each one's label
  `org.opencontainers.image.revision` (written by docker.yml) is the full SHA. Otherwise it builds them as
  before. A dry run probes once.

Expected: about 10 minutes from tag to release. The first real tag measures it.

---

## 14. The order of database migrations (2026-12-28)

Flyway refuses a migration with a lower number than one it has applied, and no setting here allows it. A test cannot see
that: its database is empty (artyomsv/code-spire#732). The first step of the required job `fast tests` therefore compares the
new files of a pull request with the base branch as it is at that moment, for each service alone
(`tools/migrations/order.mjs`), and names the next free number.

GitHub runs no pull request workflow when the base moves. `migration-order.yml` runs on each push to master, looks at every open
pull request to master, and puts a red commit status with the name `fast tests` on each head that the check would refuse now. For
a required name GitHub wants the check and the status to pass both, so the merge stops. The commit that
renames the file has no such status, and a later push to master that makes the head right again turns the status green. A merge in the seconds before this workflow has ended is not stopped. A pull request that
could not be read is named in the log and makes the workflow red. What is not proven is in docs/UNVERIFIED.md.

## References

- Prior art: `github.com/artyomsv/marauder` — `.github/workflows/`, `deploy/`
- [ROADMAP.md](ROADMAP.md) — **D10** (the gate), and the open "Packaging" item this document plans
- [SECURITY.md](SECURITY.md) — the gateway trust boundary that §5.1 must preserve
- [LICENSING.md](../LICENSING.md) — which modules are FSL and which are Apache-2.0

# Deploying Code Spire

> ## Put TLS in front of this
>
> Code Spire terminates no TLS, by design — see [`docs/TLS.md`](../docs/TLS.md) for the five
> requirements a terminator must satisfy and three worked topologies (localhost, an external proxy
> such as nginx proxy manager or Caddy, and a Kubernetes Ingress with cert-manager).
>
> Operator sessions are cookies, and in plaintext they are sniffable and **replayable** —
> authentication stops casual and unauthorised access, it does not stop an on-path attacker. It is
> also not only an encryption question: beyond a loopback origin, **no operator can sign in to a
> plaintext deployment at all**, because the session cookie is marked `Secure` and the browser
> discards it. Login then fails silently, with no error in the browser, the service or the identity
> provider. Webhook ingestion and bearer-token API access are unaffected, so a deployment can be
> running reviews that nobody can log in to see.
>
> The identity provider needs the same treatment, and the bundled Keycloak is published in plaintext
> on its own port and registers only `localhost` callbacks — `docs/TLS.md` requirement 5.
>
> This is a deployment requirement, not an optional hardening step.

Code Spire is **source-available**, not open source, and licensed per module — Apache-2.0 for the
plugin SPI, libraries and reference adapters; FSL-1.1-ALv2 for the four deployables published here.
See [`LICENSING.md`](../LICENSING.md).

## One command

```bash
install -m 600 deploy/.env.example deploy/.env   # only you can read it; then fill it in — every value is required
docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env up -d
```

The dashboard is then on `http://localhost:34700`. Sign in with the realm's dev users; the bundled
Keycloak's own admin console is on `http://localhost:34767`.

To build from a checkout instead of pulling published images, use `deploy/compose.yml` with
`--build`. Same topology, so what you verify locally is what a published install does.

## What runs

| Service | Role |
|---|---|
| `ui` | **The only published port.** Serves the dashboard *and* reverse-proxies `/webhooks`, `/api`, `/gw`, `/wk` |
| `orchestrator` | Deciders, sagas, the event store, the operator API |
| `gateway` | The webhook edge and the per-repo webhook registry |
| `worker` | Diff, context and review work; assembled-context reads |
| `postgres`, `redpanda`, `keycloak` | Storage, the bus, and the identity provider |

**No service port is published, deliberately.** The services trust `X-Forwarded-For` and `-Proto` in
production, so anything able to reach one directly could forge its apparent client address. They
refuse to start unless `SPIRE_TRUSTED_PROXIES` names who may be believed — and a zero-length prefix
(`0.0.0.0/0`, `::/0`) is refused alongside an empty value, since naming everyone is not an answer.

### Why the dashboard is also the proxy

Each service owns one URL prefix and scopes its session cookie to that path, so one service can never
receive another's credential (ADR-022). Cookies scope by host **and** path, which only isolates
anything while all four services answer on **one origin**. The `ui` image is what produces that
origin. Two consequences worth knowing before changing anything:

- **The dashboard must sit at the origin root.** Every redirect target in the services is `/` and the
  cookie paths are absolute. There is no sub-path deployment.
- **`/webhooks` must route to the gateway.** Without that route an SCM delivery reaches the SPA
  fallback instead, every delivery fails, and no review ever starts.
- **The Host header decides where login goes.** The services derive their OIDC `redirect_uri` from
  it, and the proxy answers to any Host it is sent, so a request carrying a forged one produces a
  login redirect pointing at the forger's origin. Set **`SPIRE_PUBLIC_HOST`** to the `host[:port]`
  operators actually use (`spire.example.com`, `localhost:34700`) and the proxy forwards that instead
  of what arrived. It is optional and empty by default — nothing shipped here can know the name you
  will use — and setting it breaks nothing that reaches the stack under another name: those requests
  are served, with the pinned host forwarded, rather than rejected. In Kubernetes it is the chart's
  `publicHost` value, normally the same as `ingress.host`.

## The four secrets

| Variable | What it protects |
|---|---|
| `SPIRE_ENCRYPTION_KEYSET` | Event payloads, provider credentials, assembled context |
| `SPIRE_ENCRYPTION_WEBHOOK_KEYSET` | Per-repo webhook secrets — **gateway only** |
| `SPIRE_OIDC_*_SECRET` (×3, ×4 with the run worker) | One per service, and they must differ |
| `POSTGRES_PASSWORD` / `GATEWAY_POSTGRES_PASSWORD` | Two roles, two scopes (below) |

Generate the two keysets with:

```bash
./gradlew -q :spire-encryption:generateKeyset
```

Run it **twice** — the gateway's keyset must be independent, so a compromised internet-facing edge
can decrypt webhook secrets and nothing else.

> **Never let a deployment tool generate these.** They decrypt data already at rest. A regenerated
> keyset makes every encrypted event payload, provider secret and assembled context permanently
> unreadable. This is why the Helm chart takes Secret *names* and never mints a value: Helm's
> `randAlphaNum` idiom is safe for shared state and catastrophic for keys to existing data.

## The gateway's database role

The gateway owns only the `gateway` schema — its webhook registry — and is never granted the
`orchestrator` schema, so a compromised edge can verify signatures but cannot read the encrypted
SCM/LLM token registry or the event store.

`infra/postgres-init` provisions it automatically **on a fresh volume only**. Against an existing or
external database, run these two statements as a superuser yourself:

```sql
CREATE ROLE "gateway" LOGIN PASSWORD '<GATEWAY_POSTGRES_PASSWORD>';
CREATE SCHEMA IF NOT EXISTS gateway AUTHORIZATION "gateway";
```

Do **not** widen this with a broad `GRANT`, and do not grant the gateway role membership in the main
role, to clear a permission error. Either collapses the boundary while leaving every piece of
configuration looking correct. `deploy/e2e.sh` probes the live privileges for exactly that reason.

## Bringing your own identity provider

Point `SPIRE_OIDC_AUTH_SERVER_URL` at it and drop the `keycloak` service. The realm must provide:

- **Three confidential clients** — `spire-orchestrator`, `spire-gateway`, `spire-review-worker` —
  each with an **audience mapper**, or login fails with *"No Audience (aud) claim present"*.
- Redirect URIs `<origin>/api/auth/callback`, `<origin>/gw/auth/callback`, `<origin>/wk/auth/callback`
  — **exact hosts, never a wildcard.** That list is load-bearing, not paperwork: `redirect_uri` is
  built from the request's Host header, so an entry like `https://*.example.com/*` accepts one built
  from a forged Host and hands the authorization code — an operator session — to whoever forged it.
  Pin `SPIRE_PUBLIC_HOST` as well and the forged Host never reaches the service in the first place.
- **Two realm roles**, `spire-viewer` and `spire-admin`, readable from the **access** token. Reading
  them from the ID token yields an operator with no roles, and every endpoint then denies.

`deploy/keycloak/realm-spire.json` is a working example of all of that, for development only: it has
users, client secrets, the password grant and `localhost` URIs. For a real identity provider, start
from `deploy/keycloak/realm-spire-production.json` (see "Install on any cluster", step 4).

**The issuer must be reachable under one name from both the browser and the containers.** An
unpinned Keycloak derives its issuer from the `Host` it was called on, so the two would disagree and
every token would fail validation. The bundled instance pins `KC_HOSTNAME` and sets
`KC_HOSTNAME_BACKCHANNEL_DYNAMIC` so front- and backchannel can differ while the issuer stays fixed.

## Install on any cluster

The Helm chart with the `production` preset, Postgres you run (or CloudNativePG), the chart's bundled
Redpanda, and an identity provider you already run. This installs the **reviewer only**: gateway,
orchestrator, review worker and dashboard. Agent work (harness reviews, `/fix`, the factory) needs the
run worker, which the chart can deploy for harness reviews ("The run worker on Kubernetes", below).

**Not yet run on a real cluster.** The chart renders and its invariants are checked in CI, but no
install with external Postgres and an external identity provider has been done yet
(`docs/UNVERIFIED.md`). Do the steps in this order.

1. **Namespace.** `kubectl create namespace spire`. Everything below goes in it: a pod reads a Secret
   only from its own namespace.

2. **Postgres.** Version 15 or later (the migrations use `NULLS NOT DISTINCT`). Pick one:
   - **Bundled**: the `simple` preset's single Postgres. For evaluation only (no backup).
   - **External**: set `postgres.host`, make the gateway role and schema with the two statements in
     "The gateway's database role" above, and set `postgres.provisionGatewayRole: false` if the chart
     must not make them.
   - **CloudNativePG** (operator 1.26 or later): first make the gateway role's basic-auth Secret, then
     apply the example:

     ```bash
     kubectl -n spire create secret generic spire-db-gateway --type=kubernetes.io/basic-auth \
       --from-literal=username=gateway --from-literal=password="$(openssl rand -hex 24)"
     kubectl -n spire apply -f deploy/examples/cloudnative-pg/cluster.yaml
     ```

     CloudNativePG makes the owner `spire` and its Secret `spire-db-app`; a `Database` object makes the
     `gateway` schema, owned by `gateway`. The chart reads both passwords from those two Secrets
     (`postgres.passwordSecret`, `postgres.gatewayPasswordSecret`), so each password is stored once.
     Connect to the `-rw` Service, never through a Pooler in transaction mode: the orchestrator holds
     a `LISTEN` session.

3. **The two Secrets.** The chart takes Secret names only ("The four secrets" above says why).

   | Secret | Keys |
   |---|---|
   | `secrets.existingSecret` | `SPIRE_ENCRYPTION_KEYSET`, `SPIRE_OIDC_ORCHESTRATOR_SECRET`, `SPIRE_OIDC_GATEWAY_SECRET`, `SPIRE_OIDC_WORKER_SECRET`, `SPIRE_OIDC_RUN_WORKER_SECRET` (only when `runWorker.enabled` is true), and `POSTGRES_PASSWORD` unless `postgres.passwordSecret` is set |
   | `secrets.gatewayExistingSecret` | `SPIRE_ENCRYPTION_WEBHOOK_KEYSET`, and `GATEWAY_POSTGRES_PASSWORD` unless `postgres.gatewayPasswordSecret` is set |

   They must be two different Secrets. The OIDC secrets come from step 4, so make the main Secret
   after it, or update it then.

4. **The realm.** Copy `deploy/keycloak/realm-spire-production.json` and replace the two
   placeholders: `SPIRE_REALM` with the realm name, `SPIRE_HOST` with the host the browser uses (no
   scheme, no path). Create a **new** realm from the file (a partial import into an existing realm is
   a different path). Then, for each of the four clients (the fourth, `spire-run-worker`, is needed only when you turn the run worker on; its secret is `SPIRE_OIDC_RUN_WORKER_SECRET`), open its Credentials tab, press
   **Regenerate**, and copy the secret into the main Secret's matching key. Whether Keycloak makes a
   secret on import when the file has none is not proven, so do not skip Regenerate. Give your
   operators the realm roles `spire-viewer` and `spire-admin`.

5. **Install.** Copy `deploy/examples/cloudnative-pg/values.yaml`, replace each placeholder
   (`example.invalid`, the pod CIDR in `trustedProxies`, the database host), then:

   ```bash
   helm install spire deploy/helm/spire -n spire \
     -f deploy/helm/spire/values-production.yaml -f my-values.yaml
   ```

   With an empty `image.tag` the chart pulls its own `appVersion`: a chart from a release pulls that
   release's images; this repository's chart pulls `edge`, a tag that moves. **Set `image.tag` in production** to a
   release version or a `sha-<short>`. For settings the chart does not model,
   each service takes `extraEnv` and `extraEnvFrom`. The render refuses a name the chart already sets,
   and on the gateway the master keyset or any reference to the main Secret. It cannot see a
   different Secret that also holds the master keyset: keep that key out of anything the gateway
   loads.

6. **Point the TLS terminator at the dashboard.** The `spire-ui` Service is `ClusterIP`. A terminator
   in the cluster forwards to `spire-ui.spire.svc.cluster.local:8080`; for one outside it,
   `ui.service.type` makes the Service a `NodePort` or `LoadBalancer` (`docs/TLS.md`, "Reaching the
   dashboard from outside the cluster").

7. **Check it worked.** `deploy/e2e.sh` cannot check this install: it signs in with the password grant
   and the dev realm's users, assumes the realm name `spire`, and runs `docker compose exec`. Check
   these by hand:
   - every pod is Ready: `kubectl -n spire get pods -l app.kubernetes.io/name=spire`;
   - each service answers `/q/health/ready` with `200`, for example
     `kubectl -n spire port-forward svc/spire-orchestrator 8080:8080` then
     `curl -fsS http://localhost:8080/q/health/ready` (the same for `spire-gateway` and `spire-worker`);
   - `https://<host>` signs you in through the identity provider and the dashboard shows your roles;
   - the gateway answers a forge's webhook ping (`https://<host>/webhooks/...`);
   - one review on a test pull request.

**No NetworkPolicy is shipped.** The services believe forwarded headers from `trustedProxies`, the pod
network, so on a shared cluster any pod can reach a service port and forge its apparent client
address. Add a NetworkPolicy that lets only the `spire-ui` pod reach the three services if other
workloads share the cluster (`techdebt/global/3-2-no-networkpolicy-isolates-the-services.md`).

## The factory, and why it is not on by default

The run worker — the service that executes agent runs — is behind a compose **profile**, so
`docker compose up` does not start it:

```bash
# From GHCR: the run worker and every image its units run are published (see Images below).
docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory up -d

# Or built here: compose.yml builds the run worker, but the unit images are built by hand first.
./deploy/agent/build-codex.sh          # builds, then bakes in the model catalogue
./gradlew :spire-publisher:installDist && docker build -t spire-publisher:latest spire-publisher
./gradlew :spire-model-proxy:installDist && docker build -t spire-model-proxy:latest spire-model-proxy
./deploy/egress/build.sh
docker compose -f deploy/compose.yml --env-file deploy/.env --profile factory up -d
```

**Read this before you do.** The run worker mounts the host Docker socket so it can place run
units, and a Docker socket is **root-equivalent on the host** — `docs/SECURITY.md` says so under
"What is NOT mitigated". The run worker is also the one service that executes untrusted model
output. Those two facts together are why this is a profile and not a default: a compromised run
worker is a compromised machine, and that should be something an operator opted into rather than
something that happened because they typed `up`.

`DockerSocketMountsAreOptInTest` (in `spire-arch`) enforces it: any compose service mounting the
socket must carry a profile. Delete the one line and the build fails rather than the next
`compose up` quietly mounting your socket.

**Give the container the socket's group.** The run worker runs as user 1001, not as root, so it can use the mounted
socket only when it is in the group that owns it. Without that it starts, but it can read no image and run nothing. This
command shows the group's number, on Linux and on Docker Desktop (on Windows, use PowerShell):

```bash
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock alpine stat -c '%g' /var/run/docker.sock
```

On Linux it is the number of the host's `docker` group, and `stat -c '%g' /var/run/docker.sock` on the host says the
same. On Docker Desktop it is usually `0`. Put the number in a file of your own, for example `deploy/compose.socket.yml`:

```yaml
services:
  run-worker:
    group_add: ["0"]   # the number that the command printed
```

Then add `-f deploy/compose.socket.yml` after the other `-f` in every `docker compose` command. Group `0` is a group: the
container still runs as user 1001. Do not set `user: root`; the group is enough. If you set `SPIRE_RUN_DOCKER_SOCKET`, use
that path before the first `:` of the command. A remote daemon (`SPIRE_RUN_DOCKER_HOST`) needs no group.

The cheapest mitigation is a daemon that is not this host — point `SPIRE_RUN_DOCKER_HOST` at a
remote or rootless one and drop the socket mount. **Not together with a second Docker host:** the firewall rules of that guide do not work
there ("A second Docker host", below).

### Builds that compile Java

The harness's own agent image holds Node and git and no JDK. So by default an agent writes Java that it cannot compile, and a check
command such as `./gradlew test` ends with `tool_missing` or a failure. When only the checks need a JDK, give the check its tools under
Repositories → Factory → How it builds ("Checks with tools and private images", below). When the agent must compile too, use another agent image. The image `spire-agent-codex-java25` is the same agent with
JDK 25, `curl` and `unzip`. Gradle and Maven are not in it: the repository's own wrapper (`./gradlew`, `./mvnw`) downloads the version
the repository names. This repository was built in it on Docker (docs/factory/JAVA-BUILDS-ACCEPTANCE.md); what was not tried is in
docs/UNVERIFIED.md, "The Java agent image".

**1. List the image.** A repository can choose only a name that the deployment lists. Nobody can type an image reference in the
dashboard, because the image runs beside the factory's credentials.

| | Setting |
|---|---|
| Docker (`deploy/.env`) | `SPIRE_FACTORY_TOOLCHAIN_IMAGES=codex/java25=ghcr.io/artyomsv/spire-agent-codex-java25:<version>`. Built here: `./deploy/agent/build-codex-java25.sh`, then `codex/java25=spire-agent-codex-java25:latest` |
| Kubernetes | Listed by default when the chart deploys the run worker: `factory.toolchainImages.codex.java25`. `null` takes it off the list |

You can list your own image too, for another toolchain: `harness/name=image`, with commas between entries. It must hold the same
harness and satisfy `docs/factory/AGENT-IMAGE-CONTRACT.md`.

**2. Choose it.** Repositories → Factory → How it builds → Agent image. The choice is part of what a person approves with the plan. Every build
of that ticket uses it: each plan step, a retry, a fix, and the check commands. A later change in the build setup changes only tickets
prepared after it. The other runs keep the harness's own image: reviews, replies, specifications, plans and runs started by hand.
A `/fix` runs in the agent image that the build setup names at that moment, and is refused when that name is not listed.
When a name is taken off the list, a build that needs it does not start and its ticket stops (`toolchain_unconfigured`). A changed build
setup alone does not change a prepared ticket. There are two ways on:

- **Keep the image.** List the name again, then press **Re-admit under current policy** on the ticket. This works for every stopped ticket.
- **Use another image.** Choose it in the build setup, then re-admit the ticket. When the factory wrote its specification and plan, tick
  **Regenerate specification and plan** before you re-admit. A copied ticket keeps its old image when it is re-admitted: press
  **Prepare again from the ticket** while its approval before the build is open. When its plan and build need no approval, the build starts
  at once with the old name and stops again, so list the name again instead.

The model must run in the chosen image, and the form offers that image's models. When the factory writes the specification and the plan,
the model and its level must also run in the harness's own image, because those two runs use it.

**3. Open the package hosts.** Repositories → Factory → What it may open → a list of hosts. The same list serves the agent and the check commands.
Hosts can change; the run page's Sites list names each host that was refused.

| Tool | Hosts |
|---|---|
| Gradle, its wrapper | `services.gradle.org`, `downloads.gradle.org`, `github.com`, `release-assets.githubusercontent.com`, `objects.githubusercontent.com` |
| Gradle, plugins and libraries | `plugins.gradle.org`, `plugins-artifacts.gradle.org`, `repo.maven.apache.org`, `repo1.maven.org` |
| Maven, its wrapper and libraries | `repo.maven.apache.org`, `repo1.maven.org` |

Listing `github.com` lets the agent reach every public repository there. Leave the three GitHub hosts out when the wrapper finds its
distribution without them.

A JVM does not read `HTTPS_PROXY`. So an agent or a check that goes through the run's own egress or web proxy also gets `JAVA_TOOL_OPTIONS` with `http.proxyHost`,
`https.proxyHost`, their ports and `http.nonProxyHosts`. Every JVM then prints "Picked up JAVA_TOOL_OPTIONS" on its error output; that line is
not a fault. A build script that sets `JAVA_TOOL_OPTIONS` itself replaces it and downloads nothing. Maven 3.9 reads these properties only with
`-Daether.connector.http.useSystemProperties=true`, and Maven 4 only with `-Daether.transport.apache.useSystemProperties=true`. Both are in the
variable, each with an option that hides the warning about it. Maven 3.8 needs neither. A corporate CA bundle (`SPIRE_RUN_CA_BUNDLE_PATH`) does not reach a JVM either: put the CA in the
trust store of your own image.
Yarn 2 and later read no proxy variable, so the same agents and checks get `YARN_HTTP_PROXY` and `YARN_HTTPS_PROXY`. They replace `httpProxy`
and `httpsProxy` of `.yarnrc.yml`. Yarn has no list of hosts that go direct, so it also asks a registry on `localhost` through the proxy, and fails.
npm, pnpm, Gradle and the Gradle and Maven wrappers use the proxy as it is. These do not:

| Tool | What to do |
|---|---|
| corepack 0.37 (in Node 22.24 and 24.24), and `fetch` of Node itself | Put `NODE_USE_ENV_PROXY=1` before the command (measured with Node 22.24.0). Every Node program of that command then uses the proxy, also for `http://[::1]`, which fails; `localhost` and `127.0.0.1` stay direct |
| A Kotlin script with `@file:DependsOn` | It reads a proxy only from `~/.m2/settings.xml` (read in its source, not measured). The Kotlin compiler itself downloads nothing |

A corporate proxy that an agent or a check uses directly, with no proxy of the run between (Docker, with `SPIRE_RUN_EGRESS_MODE` off, or a check
of a repository with no choice under "What it may open"), is not translated for a JVM or for Yarn: only programs that read `HTTPS_PROXY` use it. Set the JVM's
proxy in your own image, or choose a list of hosts.

**4. Give it room.** A run has 2 CPUs and 4 GiB. `/tmp` is in memory, up to 2 GiB, and counts against that. The checks have the same limits.

| | Memory | CPU |
|---|---|---|
| Docker | `SPIRE_RUN_AGENT_MEMORY_MIB` (4096) | `SPIRE_RUN_AGENT_CPU_MILLIS` (2000) |
| Kubernetes | `runWorker.runs.limits.memory` (4Gi) | `runWorker.runs.limits.cpu` (2) |

On Docker an agent or a check may also have `SPIRE_RUN_AGENT_MAX_TASKS` (512) processes and threads. **Set it to 4096 for
Java builds:** the fast tests of this repository needed 555. All programs of a host share one number (`cat /proc/sys/kernel/pid_max`), so slots
times the limit must stay well below it. Too few threads show as
`unable to create native thread`. On Kubernetes the cluster sets this limit.

The limits are for every run of the run worker, not for one repository. On Kubernetes raise the quota in the same change, or the render
refuses it and names the value it needs. Every slot counts twice there ("Several builds at a time", below). For 8 GiB and 4 CPUs with the default slots:

```yaml
runWorker:
  runs:
    limits: {cpu: "4", memory: 8Gi}
    quota:
      limits.cpu: "44"
      limits.memory: 59Gi
```

Add up what the build starts: the Gradle daemon (`org.gradle.jvmargs`), one Kotlin or compiler daemon, and one JVM for each test worker.
A project whose `gradle.properties` says `-Xmx3g` with `-XX:MaxMetaspaceSize=1g` does not fit in 4 GiB. Raise the limits, or lower
the heap in the command: `./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m testFast`.

**5. Write the check commands.** A step and a check may compile and run the fast tests, those that need no Docker. There is no Docker daemon
in a run, so tests with Testcontainers fail there: leave them to the CI of the pull request.

- Put all Gradle work in one command (`./gradlew compileJava testFast`). Each check command is a container of its own, so a second one
  downloads everything again.
- The working copy of a check is on a disk of 2 GiB, with the build output in it.

**The cost.** Nothing downloaded is kept: every plan step and every check command downloads the wrapper's distribution and all libraries
again. That takes time from the ticket's time limit and the verify time limit, and traffic. The image itself is a JDK larger than the
agent's own, and a node or a Docker host pulls it once for each version.

### Several builds at a time

The run worker does 2 reviews and 1 factory run at once by default. A specification, a plan, a build, a `/fix` and a
check each take one build slot until they end. Reviews have slots of their own and never wait behind a build.

| | Build slots | Review slots |
|---|---|---|
| Docker (`deploy/.env`) | `SPIRE_RUN_BUILD_CONCURRENCY` (1) | `SPIRE_RUN_REVIEW_CONCURRENCY` (2) |
| Kubernetes (chart value) | `runWorker.buildConcurrency` (1) | `runWorker.reviewConcurrency` (2) |

Each is a whole number of at least 1. The run worker logs both numbers when it starts ("run slots of this worker").

**Work waits for a free slot in the database.** The run worker tells the orchestrator its build slots every 30 seconds, and
the orchestrator sends no more work than that. What goes first: a check, then a build that continues an item (a later
step, a retry, a fix), then a first build, then a specification or a plan. Inside each kind the repository with the fewest
runs in hand goes first. Work that waits moves up one kind every 30 minutes. A `/fix` and a run that you start by hand do
not wait here, but they count.

- When work waits and no run worker with a build slot has reported for 90 seconds, the bell says so. Start the run worker,
  or switch its build lane on.
- A run that a working run worker reports keeps its slot until it ends. Any other run, for example one of a worker that went silent, no longer counts
  `SPIRE_FACTORY_SLOT_HOLD_LIMIT` (90m; chart value `factory.slotHoldLimit`) after its agent started, or after its own start when no agent did, and the bell names it. Keep this above `SPIRE_FACTORY_WALL_CLOCK_SECONDS`, or the orchestrator logs a warning.
- An older run worker does not report. While no worker has ever reported, all work is sent at once, as before.
- Work that needs a finished build waits for the host that has it. When that host takes no work while another one does, a check or a build waits
  `SPIRE_FACTORY_HOST_WAIT` (60m; chart value `factory.hostWait`), counted from the moment that this work is first found with its host away. After a time in which no run worker takes work, it counts from zero again. Then a check ends as "could not run", a later
  plan step asks you, and a retry starts from the base. A delivery waits without a limit, because nothing is lost by it. The bell and the item say so. Start the run worker of that host to end the wait.
  When it runs already, its build lane is off, or `cs.run-commands` has fewer partitions than there are run workers (`SPIRE_RUN_TOPIC_PARTITIONS`), or the host has a new name ("The name of the host").
  With one host that keeps its name nothing waits for this. When the host got a new name and the disk is gone, a delivery of an older build waits until you stop its item.
  When the disk is lost and the host keeps its name, the delivery does not wait: its permit ends and the item stops with `publication_permit_expired`.
- To go back to an older run worker, stop the new one, wait until the orchestrator has read its last message, empty the
  table `orchestrator.run_worker`, and check after a minute that it is still empty. Else work waits for ever. The commands are
  in `docs/HISTORY.md`, "Upgrading from v0.4.0". To go back to v0.5.0 or older when `cs.run-commands` has more than one partition (always on Kubernetes), first give each one a saved
  place while no run worker runs. Else the older worker can skip a `/fix` without a word (same file, "Upgrading from v0.6.0", "Work goes to a run worker with a free slot").

**Each run worker gets only what it has room for.** It reports the runs that it has, and the orchestrator sends new work to the one with the most free slots. While an old
run worker finishes its work beside a new one, the new one takes work at once. For this the topics of the runs need at least one partition for each run worker.

- On Kubernetes the chart sets 12 (`SPIRE_RUN_TOPIC_PARTITIONS`), and the run worker makes or raises them when it starts. On Docker the default is 1 and
  the worker asks the broker nothing. One run worker needs no more. How to have more on Kubernetes: "Several run workers", below.
- **Run workers on different hosts can all build** (artyomsv/code-spire#680; "A second Docker host", below). A check, a plan step or a retry goes to a host that can
  read the build, and waits while that host is full or away. It can still reach a wrong host: after a rebalance, by its key, or when the build names no host. The run worker there starts nothing and gives it back, and the orchestrator sends it again. Tried live once, with one check that a person sent to the wrong host by hand; not with a plan step, a retry or a rebalance.
  The cleanup of finished builds runs on every run worker, also with
  the build lane off, and each one removes only the disks of its own host. A build whose disk was already dropped can be closed by any Docker host ("The name of the host", below).
- **Up to v0.6.1, a run worker of another host could record a build as removed that was still there.** Those volumes stay on the host that built it, and nothing removes them later. An ended run is no proof
  that its volumes can go: a later plan step or a retry can still start from them. Remove only what the system has recorded as removed and no build at work reads. This names those runs:
  `SELECT r.run_id FROM runworker.work_run r WHERE r.released_at IS NOT NULL AND NOT EXISTS (SELECT 1 FROM runworker.work_run s WHERE s.start_from_run_id = r.run_id AND s.state = 'building')`.
  List the volumes of one of them with `docker volume ls --filter label=dev.codespire.runId=<run_id>`.
- With a broker of your own, the run worker's user needs the right to describe, create and alter `cs.run-commands` and `cs.review-runs`. If the broker refuses, or gives no answer in 10
  seconds, the log has one warning for each topic with the commands to do it by hand, and the worker starts all the same. When the broker is only away,
  the worker tries again each minute, not in a drain. With `rpk topic add-partitions` the number is what is added, not
  the new total.
- Partitions can be added and never taken away. A lower number changes nothing.
- The log says `reads partitions [...] of cs.run-commands` each time that the broker gives a worker some.

**On Docker**, one slot needs up to 2 CPUs and 4 GiB for its agent (`SPIRE_RUN_AGENT_CPU_MILLIS`, `SPIRE_RUN_AGENT_MEMORY_MIB`), plus its helper containers. Nothing checks the host:
make sure it has that much free for every slot, reviews included. Then set the variable and run `docker compose up -d`
again with the same files and profile. A build slot number that is not a number stops the worker, with a message that
names `smallrye.messaging.worker.build-runs.max-concurrency`.

**On Kubernetes**, raise the quota of the run namespace (`runWorker.runs.quota`) in the same change. The quota holds every
slot twice, because a deploy lets the old run worker finish beside the new one ("A deploy waits for running work", below). For one
more build slot, add to what you have now:

| Quota key | Add for one more build slot | Default (2 reviews, 1 build) | For 2 reviews, 2 builds |
|---|---|---|---|
| `pods` | 6 | 27 | 33 |
| `requests.cpu` | 900m | 4 | 4900m |
| `requests.memory` | 2752Mi | 10Gi | 12992Mi |
| `limits.cpu` | 9000m | 32 | 41 |
| `limits.memory` | 10368Mi | 35Gi | 46208Mi |
| `persistentvolumeclaims` | 4 | 13 | 17 |
| `requests.storage` | 8Gi (two times `runWorker.runs.disk.size`, and two times the larger of it and 2Gi) | 26Gi | 34Gi |

```yaml
runWorker:
  buildConcurrency: 2
  runs:
    quota:
      pods: "33"
      requests.cpu: 4900m
      requests.memory: 12992Mi
      limits.cpu: "41"
      limits.memory: 46208Mi
      persistentvolumeclaims: "17"
      requests.storage: 34Gi
```

- The limits are for the default `runWorker.runs.limits` (2 CPUs, 4Gi). If you raise those, add twice the difference to `limits.cpu` and
  `limits.memory` for every slot, reviews included ("Builds that compile Java", above).
- The requests are for the default `runWorker.runs.requests` (250m, 1Gi). If you raise those, add twice the difference for every
  slot and once the difference for the sign-in.
- A build slot can hold two disks at once. A build that starts from an earlier build's checkpoint (a later plan step
  or an ordinary retry) has its own disk and the earlier build's, each of `runWorker.runs.disk.size`. A land fix and its retries
  clone the approved branch head, so they mount only their own disk; the disk of a failed fix is kept, like that of a build that waits. A check has the build's disk and one of
  its own, always 2Gi. So with `disk.size: 5Gi` a slot needs 10Gi, and with `1Gi` it needs 3Gi, each of them twice in the quota. A build that
  waits needs one disk more.
- One more review slot needs the first five rows, and no claim and no storage.
- The cluster itself must have that much free. The quota is a limit and reserves nothing.
- This is all for one run worker (`runWorker.replicas: 1`). With more, take each number of the column "Add" once for every run worker.
- With `runWorker.drainSeconds: 0` a deploy leaves no old run worker at work for long, and with one run worker half of the column "Add" is enough. The render then asks
  for each slot once, and not for the self-check. But a deploy still starts the new worker beside the old one. Its self-check makes four pods, and then it takes work before the old one stops. With a
  quota of exactly the smallest values, deploy when nothing runs. Or give the quota that a drain needs, the smallest values that the render names with `drainSeconds` above 0. For 2 reviews and 1 build at the default sizes these are
  23 pods, 3200m and 9152Mi of requests, 30500m and 33152Mi of limits, 4 claims and 8Gi of storage.
  With more than one run worker the render counts all this itself ("Several run workers", below).
- The render refuses a quota that is too small for the slots of the new and the old run workers, one seat sign-in and the four pods of the new
  worker's self-check. It names each key and the smallest value
  that fits. It reads only these forms: pods and claims as `14`, CPU as `2` or `500m`, memory and storage as `5Gi` or
  `512Mi`. A quota key in another form (`0.5`, `1.5Gi`, `18G`) is not checked. `requests.cpu` and `requests.memory` are
  also not checked when that value of `runWorker.runs.requests` is in another form, and `requests.storage` is not checked
  when `runWorker.runs.disk.size` is. The render says nothing about a key it did not check.
- The smallest value leaves no room for more. An approved delivery makes a publisher pod that takes no slot (requests 100m
  and 256Mi, limits 1 CPU and 2Gi). The default quota has room for one beside a full house, and the table keeps it.
- With `runWorker.buildLane: "off"` there are no build slots, so the render asks no room for them.
- Set the numbers of the sum only with chart values. The render refuses these names in `runWorker.extraEnv`, also with a
  profile in front (`_PROD_SMALLRYE_...`): `SPIRE_RUN_BUILD_CONCURRENCY`, `SPIRE_RUN_REVIEW_CONCURRENCY`,
  `SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY`, `SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY`,
  `SPIRE_RUN_BUILD_LANE`, `SPIRE_RUN_K8S_REQUEST_CPU`, `SPIRE_RUN_K8S_REQUEST_MEMORY`, `SPIRE_RUN_AGENT_CPU_MILLIS`, `SPIRE_RUN_AGENT_MEMORY_MIB`,
  `SPIRE_RUN_K8S_DISK_SIZE` and `SPIRE_RUN_DRAIN_SECONDS`.
- The render cannot see such a setting in two other places, so never put it there, or the worker needs more than the quota
  was checked for. One is a Secret or ConfigMap of `runWorker.extraEnvFrom`: the two `SMALLRYE_` names, and any of
  these names with a profile in front. The other is a Java option or a file of settings that `runWorker.extraEnv` names
  (`JAVA_TOOL_OPTIONS`, `QUARKUS_CONFIG_LOCATIONS`, `SMALLRYE_CONFIG_LOCATIONS`).

**A build that waits or failed keeps its claim.** It keeps it while it waits for your decision, and for
`runWorker.runs.heldRetention` (7 days) after it failed or was stopped. So size `persistentvolumeclaims` and
`requests.storage` for the builds that may wait, not only for those that run: one claim of
`runWorker.runs.disk.size` for each of them, on top of the two for each build slot, or the four
with a drain (`runWorker.drainSeconds` above 0). This is for one run worker. With more, count the four once for each of them, also without a drain ("Several run workers"). With one build slot the default of 13 claims has room for 9 such builds. A full quota fails a new run with
`quota_exceeded`, and a check with `runtime_quota_full`. Neither waits for room, and a build, a `/fix` or a check is not tried again by itself.
A build of an item that stopped at a limit of its profile waits too, because an admin can raise the limits. It waits for the approval
lifetime of the item's profile, counted from the stop. Then it is ended, and the 7 days begin.

**Let the run worker finish before you update or restart it.** A restart loses every running build, `/fix` and check, and with
more slots that is more of them. A person must then ask again for each `/fix`, and start each work item again. With an API key that needs a new ticket ("When a build is lost", below). So the worker can
drain first: it takes no new work, finishes what it has, and says when nothing is left. On Kubernetes a deploy asks for this by itself. On
Docker you ask.

On Docker:

```bash
docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory exec run-worker spire-drain 4260
```

The number is how many seconds to wait at most. 4260 covers one run at the default time limits with one image pull; without a build
store 3600 is enough. A run can take longer, for example when it waits for a check, pulls several images, or its build store or the message broker is slow. The command then ends
with 1: call it again before you update. If you raised a time limit of the runs, raise it here too. The command ends with one of these:

| Exit code | Means | Do |
|---|---|---|
| 0 | nothing is left. A call that you ended at that very moment ends with 0 too, and says so | update or restart at once |
| 1 | the worker is not drained. The text says why: the time is over, or the worker cannot go on | when the time is over, run the command again to wait longer, or accept the loss. The worker's log names the runs |
| 2 | the text says which: the worker did not answer in 10 seconds, or in the time you gave when that is shorter (the command took its question back, so the worker does not drain later); it started again meanwhile and does not drain; it is not ready yet; or the command ran as another user than the worker, root for example | look at the log of the worker. When it is still starting, run the command again. As another user nothing was asked: run the command as it is above |
| 64 | the command was called with anything but one whole number from 1 to 99999. Nothing was asked | correct the number |

- **A drain cannot be taken back.** A drained worker takes nothing until it starts again. If you do not update, run the same
  `docker compose` command with `restart run-worker` in place of `exec run-worker spire-drain 4260`.
- When the reason after exit code 1 is a heartbeat that the worker cannot write, the worker also stops by itself, usually within about
  30 seconds, and Docker starts it again. The runs in hand are lost and the new worker takes new work, so ask for the drain again before the update.
  When the text says that nothing was drained, the worker still takes new work.
- A result that the message broker has not taken counts as work, so the drain waits for it. The worker's log names such a run with "its answer is not sent". When the
  broker stays away, the command ends with 1 at its time limit. The next worker sends the result of a build, a delivery or a check, because it is stored. The result of a
  `/fix`, a run that you started by hand, a specification, a plan or a review is not stored: bring the broker back and run the command again, or the update loses it. A run with a lost result keeps
  saying "running", and can hold its build slot until `SPIRE_FACTORY_SLOT_HOLD_LIMIT` (90 minutes after its agent started). A cancel does not end it.
- After exit code 0 you can ask again at any time, and each call gets an answer of its own.
- With one worker, all factory work and reviews wait until the new one starts. The bell can show `FACTORY_NO_RUN_WORKER`
  meanwhile. A delivery that you approve is still made until the command ends with 0, and so are a cancel and a hold.
  The cancel of a seat sign-in is the exception: it waits for the next worker, and the drain waits for that sign-in. A person has 14 minutes
  at most to approve it, and its result and its clean-up come after that.
- **After exit code 0 the worker makes no delivery.** Restart it or update it soon. It gives each permit back, and the orchestrator sends another about once a minute, so the
  delivery is made after the next start. When no worker is up at the moment when a permit is sent, the item stops with `publication_permit_expired`.
- The container can read `unhealthy` in a drain, because its health check asks whether it takes new work. Nothing is wrong. A tool that
  restarts unhealthy containers would end the drain, so switch it off first.
- To stop waiting, press Ctrl+C. The worker goes on with its drain. To end the command from another terminal, use the same `docker compose`
  command with `exec run-worker pkill -f bin/spire-drain`. It ends every call that waits, each with exit code 143, or with 0 when the worker finished just then.
- A `/fix` that you ask for in a drain of more than 30 minutes may be reported as failed, when a review fix takes its place. It is then cancelled, and the new
  worker does not run it, or ends it a moment after its start. Ask for it again after the update.
- A check that was sent just as the drain began, and that waits longer than its own time limit plus 15 minutes, is reported as
  `verify_could_not_run`. A person must then answer its gate. The next worker does not begin the old check.
- The stop itself does not change: work that is left when the container stops is lost, as before.

**A deploy waits for running work** on Kubernetes. The new run worker starts beside the old one. When it is ready, the old pod gets its
stop, and it first drains for up to `runWorker.drainSeconds` (6000). It ends as soon as nothing is left. The new worker takes all new work meanwhile.
Work that is left after that time is lost. The drain also ends early, and loses what still runs, when the old worker cannot write its heartbeat.
A new worker that refuses to start is never ready, so the old one goes on.

- **The old pod can stay for up to 102 minutes** in `Terminating`: 6000 seconds for the drain, and 90 for its stop. This shows it:

  ```bash
  kubectl -n <namespace> get pods -l app.kubernetes.io/component=run-worker
  ```

- **6000 covers one run at the default time limits.** The longest run is 5973 seconds: a work item's build, with its image pulls, its wait for a check, the questions to a build store and the
  removal of its pods. If you raise a limit, raise this too, or the new run worker refuses to
  start and its log names both numbers. Each second counts once for `SPIRE_RUN_MAX_WALL_CLOCK_SECONDS`, twice for
  `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` and `SPIRE_RUN_K8S_INIT_TIMEOUT`, four times for `SPIRE_RUN_K8S_SEAL_DEADLINE` and five times for
  `SPIRE_RUN_K8S_UNIT_START_TIMEOUT`. With `runWorker.buildLane: "off"` 3750 is enough. It is never less than 1005, because of a seat sign-in: 14 minutes
  for its person, 75 seconds for its end, and three times `SPIRE_RUN_RESULT_ACK_SECONDS` (30). That last one, the wait for the message broker, counts once
  for a work item's build, two times for a review and three times for a `/fix` too. Up to 57 seconds there need no other change. With more, raise `runWorker.drainSeconds`, and above 105 a record age too
  (docs/HISTORY.md, "Upgrading from v0.6.0").
- **The old worker's runs do not hold back the new one.** They count against the old worker only, so the new one takes work at once. They take slots of the new
  worker in two cases: the old one is of a version that does not report its runs, or it stopped or went silent with work left. Then they count until
  each run is closed or `SPIRE_FACTORY_SLOT_HOLD_LIMIT` has passed. A build that finished on the old one keeps one slot free on the new side for its check, for 2 minutes at most.
- **Do not deploy again before every old pod is gone.** The quota has room for the new and the old run workers of one deploy. A full quota fails a run.
- **To end a drain by hand,** and lose what still runs, end the command that waits in the old pod. The worker then stops at once. That took 8 to 15 seconds in the live test. It takes longer
  when the message broker is away: 36 seconds were measured, and 75 with a specification run at work too. The pod has 90 seconds for its
  stop. When they are over, Kubernetes kills the worker, most likely while it closes its connections to the broker. The builds are cut before. A result that was still being sent again can be lost:

  ```bash
  kubectl -n <namespace> exec <old pod> -- pkill -f bin/spire-drain
  ```

- **A message broker that is away keeps the old pod** until `runWorker.drainSeconds` is over: a result that is not sent counts as work. The new worker
  can send a stored one too, and then the old pod ends. When the time is over, the result of a `/fix`, a run that you started by hand, a specification, a plan or a review is lost, because it
  is not stored. The result of a work item's build, a check or a delivery is stored.
- **A run with a lost result keeps saying "running".** Nothing runs any more, and a cancel does not end it. When it was a `/fix`, a run that you started by hand, a
  specification or a plan, it can also hold a build slot until `SPIRE_FACTORY_SLOT_HOLD_LIMIT` (90 minutes after its agent started; chart value `factory.slotHoldLimit`). With one build slot, no
  specification, plan, build or check starts before that. Its branch may be pushed, without a pull request.
  A result that the broker refuses each time, for example because it is too large, leaves its own run "running" too. While its worker still reports, that run gives its build slot back after about 2 minutes. It holds no other result back.
- **To lower the quota together with the slots, do it in two deploys.** The chart sees only the new values, and the old worker still has pods for its old ones. A quota that is lowered
  too early refuses the pods that its runs still need, and the self-check of the new worker. So first deploy the smaller `reviewConcurrency`, `buildConcurrency`, `runs.limits`, `runs.requests` or `runs.disk.size`, or `buildLane: "off"`, with the old
  quota written in your values. When the old pod is gone, deploy the smaller quota. Builds that wait for a decision, and builds that failed or were stopped, keep their claims, at the old size. So before you lower
  `persistentvolumeclaims` or `requests.storage`, look at what is in use: `kubectl -n <run namespace> describe resourcequota`. The same holds for a smaller quota with `runWorker.drainSeconds: 0`.
- **`runWorker.drainSeconds: 0` switches the drain off.** A deploy then loses running builds, as a restart does, and with one run worker the smaller quota is enough. Set it
  while nothing runs: the pod that is replaced still drains with its own number. A missing value is 0 too, so after `helm upgrade --reuse-values` from an
  older chart nothing drains.
- **Do not use the deploy strategy `Recreate` with a drain,** for example from a kustomize patch of your own. No new run worker starts until the old pod is gone, for up to `drainSeconds`, and a command that waits for the
  rollout fails. Remove the patch, or set `runWorker.drainSeconds: 0`.
- **A scale to 0 and the drain of a node wait too.** Before `helm uninstall`, `runWorker.enabled: false`, or a change of `runWorker.runs.namespace` or
  `runWorker.runs.createNamespace`, scale the run worker to 0 and wait until its pod is gone. Each of them takes away the rights that the worker needs to
  finish. When the chart made the run namespace, the disks of builds that wait for a decision go with it. A cluster or a tool that gives a pod less time than this still loses its builds.
- **The pod's own token must outlive the drain.** Kubernetes does not renew the token of a pod that is ending. So the chart asks for one
  that lives six times as long as the whole ending, 36540 seconds. If your API server gives tokens a shorter life
  (`--service-account-max-token-expiration`), a drain can lose its rights in the middle, and its builds with them.
- **A restart by a liveness or startup probe has 90 seconds in all.** When the worker's own liveness is down, or the worker does not answer the hook, it does
  not drain and the stop gets that time (about 10 seconds less when it did not answer). When the probe failed only because answers were slow, the worker
  drains inside those 90 seconds. A run that needs longer is cut about 2 seconds after them, and another check of the leases reports it about 10 minutes later.
  A result that only the worker's memory holds then (a `/fix`, a run that you started by hand, a specification, a plan or a review) is lost.

**After the message broker was away, restart the orchestrator and the run worker.** This is a known fault and the drain does not cause it
(artyomsv/code-spire#749). In the live test, after each of three broker restarts, one or more channels of the orchestrator or the run worker read nothing more, and
their health still said UP. Then no new work is sent, a finished check is not heard, or an approved delivery ends with `publication_permit_expired`. A
channel shows it only when its next message comes, so do not wait for a sign. On Kubernetes:

```bash
kubectl -n <namespace> rollout restart deployment spire-orchestrator
kubectl -n <namespace> rollout status deployment spire-orchestrator
kubectl -n <namespace> rollout restart deployment spire-run-worker
```

The old run worker finishes its runs first, but it may not hear a cancel or a delivery any more. On Docker let the run worker drain before you restart it.

### The name of the host

Each finished build is kept on the host that made it, and its row in the database has the name of that host. Only a run worker of the same host removes the disk of the build and says that it is gone. Once the disk was dropped, because a build store has the build, a run worker of any Docker host can close it. You need to do something here in four cases only.

| Runtime | Name of the host |
|---|---|
| Docker | the id of the Docker daemon (`docker info --format '{{.ID}}'`) |
| Kubernetes | the name of the run namespace |

`SPIRE_RUN_HOST_ID` (chart: `runWorker.hostId`) replaces that name. It takes 1 to 128 letters, digits, colons, dots, underscores or hyphens, and starts with a letter or a digit. **No other host may have the same name.** Set it:

- **with Podman,** also when you have one host only. Podman gives a new id for each question, so it has no name, and the run worker refuses to start.
- **with a proxy in front of the Docker socket that refuses `/info`.** The run worker then refuses to start too. It also refuses when Docker is down or slow at that moment. Then set nothing: start the worker again when Docker answers.
- **for cloned machines.** A copy of a machine has the same Docker id as the first one. The run worker cannot see that, and one of the two would record the builds of the other one as removed.
- **for two clusters on one database whose run namespaces have the same name.** The run worker cannot see that either.

**Never run two run workers with two names on one Podman, or behind such a proxy,** also not for a moment while you change the name. Nothing shows them that they share it, and one can remove what the other one has just started. Stop the old one first.

**When the name of a host changes,** nothing cleans up the builds that it made before. The name changes when you set or change `SPIRE_RUN_HOST_ID`, and when Docker loses its id
(the file `engine-id` in its data folder). When the run worker starts and finds only builds of other hosts, its log has one warning with these statements. You can also run them yourself, with the two names from the log
("this worker makes its run units on the host ..."). The log has one group for each other host with open work. Run only the group with the old name of this host, and run all of that group:

```sql
UPDATE runworker.work_run SET held_on='<new>' WHERE held_on='<old>';
UPDATE runworker.work_run SET published_on='<new>' WHERE published_on='<old>';
UPDATE runworker.work_run SET given_back_on='<new>' WHERE given_back_on='<old>';
UPDATE runworker.work_verify SET ran_on='<new>' WHERE ran_on='<old>';
INSERT INTO runworker.work_guest(host,run_id) SELECT '<new>',run_id FROM runworker.work_guest WHERE host='<old>' ON CONFLICT DO NOTHING;
DELETE FROM runworker.work_guest WHERE host='<old>';
UPDATE orchestrator.factory_run SET held_host='<new>' WHERE held_host='<old>';
```

The last one is for the queue of the orchestrator. Without it, a check, a plan step or a retry of an older build waits for the old name until the run worker with the new name has told the orchestrator where the build is, at its next cleanup (each 10 minutes). It tells this only of builds that are still on its disk, and after a change back to the old name too. Do not run them for a host that is new. Run them soon: on Docker a delivery that was open under the old name ends after two hours. When its publisher was started, it ends with "may have pushed", although the publisher may still be on this host. When none was started, it ends with "nothing was pushed". On Kubernetes it stays open, and its build and what is left of its publisher are kept, until the statements ran. Then the run worker looks for the publisher and records what it finds.
**Run only statements with a name that this host had before.** Never use the name of another host: its builds would be recorded as removed while they are still there.

**Builds without a host.** A run worker of v0.6.1 or older wrote no host. A run worker names such a build when its own runtime lists it. It names all of them when its build lane is on and no other host of
its runtime has ever started on this database. So with one host you do nothing. With more than one host, a build can stay without a name, for example when only its volume is left. No run worker removes it then,
and the log has a warning at each start of a run worker that builds. A build on Docker whose disk was already dropped needs no name: any Docker host closes it. This lists the others:

```sql
SELECT run_id, held_by, state FROM runworker.work_run
WHERE held_on IS NULL AND released_at IS NULL AND unit_spec IS NOT NULL AND state <> 'building'
  AND (handoff_dropped_at IS NULL OR held_by <> 'DOCKER');
```

Look on each host for what is left of one, with `docker ps -a --filter label=dev.codespire.runId=<run_id>` and `docker volume ls --filter label=dev.codespire.runId=<run_id>`. Then give it the host that has it, as that
host's log names it. When no host has anything of it, any of them will do:

```sql
UPDATE runworker.work_run SET held_on='<host>' WHERE run_id='<run_id>' AND held_on IS NULL;
```

### Several run workers

On Kubernetes the chart can run up to 12 run workers side by side (`runWorker.replicas`, 1 by default). Two of them ran live on a local cluster with a
stand-in agent (docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md). What was not tried is in docs/UNVERIFIED.md, "Several run workers on Kubernetes".

**What you get.** Each run worker has all the slots of `reviewConcurrency` and `buildConcurrency`, so two of them do twice as much. When one dies, the other ones go on. They end the runs
of the dead one: a build is reported as failed after about 10 minutes ("When a build is lost", below). A delivery that was at work is taken over too, and usually ends with
`publication_permit_expired`, although its push may have landed. So look at the branch before you try again. To do more at once on one node, raise the slots instead: that costs less.

**When a build is lost** because its run worker died, its run fails with `SALVAGE_FAILED`. Nothing was pushed. Nobody knows how many tokens the build used. What you can do depends on who paid:
- **An API key:** the item cannot go on. Readmit, Recheck and Retry build all stop at `run_usage_unknown`, because the limit on the item's cost cannot be checked any more. No button and no setting takes this mark away, also not a price for the model.
  Look at the spending on the vendor's own page. Then close the ticket and make a new one with the same text: a new item starts with no mark. This way was not tried live.
- **A subscription seat:** its builds cost nothing per token, so the item gets no such mark. Press Readmit, or Retry build when the item waits at its verify gate. This comes from reading the code and was not tried after a lost build.

**A takeover while a run is at work has the same result.** When a person takes the item over during a build that an API key pays, the build is cancelled and often reports no tokens. Continue, Back to plan and Start over
are then all refused, because the usage is unknown. This was seen live. Close the ticket and make a new one, as above. To avoid it, wait for the end of the build before you take the item over. A build on a subscription seat does not have this problem.

The lost build keeps its claim for `runWorker.runs.heldRetention`, and the claim counts in the quota.

**First raise the quota, in the same change.** Each run worker counts twice, because a deploy lets the old one finish beside the new one. For one more run worker with 2 reviews and 1 build, add to what you have now. When your quota counts the slots once, because it was made without a drain, take the last column:

| Quota key | Add for one more run worker | For two run workers |
|---|---|---|
| `pods` | 18 | 45 |
| `requests.cpu` | 2700m | 6700m |
| `requests.memory` | 8256Mi | 18496Mi |
| `limits.cpu` | 27 | 59 |
| `limits.memory` | 31104Mi | 66944Mi |
| `persistentvolumeclaims` | 4 | 17 |
| `requests.storage` | 8Gi | 34Gi |

```yaml
runWorker:
  replicas: 2
  runs:
    quota:
      pods: "45"
      requests.cpu: 6700m
      requests.memory: 18496Mi
      limits.cpu: "59"
      limits.memory: 66944Mi
      persistentvolumeclaims: "17"
      requests.storage: 34Gi
```

- The render refuses a quota that is too small and names each key. With more slots, or with other `runs.limits`, `runs.requests` or `runs.disk.size`, the numbers grow as in "Several builds at a time", once for each run worker.
- **With `runWorker.drainSeconds: 0`** the numbers are the same. A run worker that a deploy stops leaves the pods of its runs, and another one removes them about 10 minutes later. The deploy does not wait for that, so the new run workers need
  room beside those pods. Before you deploy again or lower the quota, wait until they are gone from the run namespace too, not only the pods of the old run workers.
- **If you come from a version without `runWorker.replicas`, deploy two times.** First the new version with one run worker, while nothing runs. When the old pod is gone, deploy again with the
  replicas and the quota (docs/HISTORY.md, "Upgrading from v0.6.1"). The second deploy does not replace the run worker that is there.
- **To have fewer run workers, deploy two times too.** First lower `replicas`. The pods that go finish their work first, as in a deploy. When they are gone, lower the quota.
- **12 is the most.** A run worker gets work only from partitions of its own, and the chart asks the broker for 12 in each topic of the runs. To have none for a while, scale by hand: `kubectl -n <namespace> scale deployment/spire-run-worker --replicas=0`. The next deploy sets the number back.
  **Do not set `runWorker.enabled: false` for that.** With `runWorker.runs.createNamespace: true`, the default, Helm then removes the run namespace, with the disks of all builds that wait or were kept.
- **With a broker of your own, look at the partitions first.** When it refuses to make or raise them, the run workers start all the same, with a warning in the log. A topic with fewer partitions than run workers then leaves some of them
  without that work. The warning has the command to add them by hand.
- **They go to different nodes when they can.** This is a wish and not a rule, so two of them can also be on one node. The units have a wish of their own: a node with no other unit.
- **A node drain does not take two ready ones at the same moment** (a `PodDisruptionBudget`): one run worker may be missing. The second one goes as soon as the replacement of the first is ready on another node, also when the first
  still finishes its work. So both can finish their work side by side, each for `drainSeconds` at most. With one run worker the drain takes that one. A run worker that is not ready may go at any time.
  When no other node has room for the replacement, the drain waits before it takes the second. Add a node, or set `replicas: 1` before the drain.
- **Change the number only with `runWorker.replicas`.** `kubectl scale` and an autoscaler ask neither the quota nor the limit of 12. Then a run fails with `quota_exceeded`, and the next deploy can set the number back. To scale to 0
  by hand, to stop the run worker, is fine.
- **To see that each one gets work,** look at its log: `kubectl -n <namespace> logs -l app.kubernetes.io/component=run-worker --prefix --tail=-1 | grep "reads partitions"`. The last such line of each pod must
  name at least one partition. With a stopped or an old pod the numbers can move, so look again when the deploy is over. This line is about factory work (`cs.run-commands`), so with
  `buildLane: "off"` there is none. For reviews ask the broker: `rpk group describe spire-run-worker-reviews` must name every run worker as a member with a partition of `cs.review-runs`.
- **The kept work of a build is on a disk in the run namespace,** so any run worker can go on with it. With storage that is tied to a node, the pods of that build still go to that node.
- **When several run workers start at once** beside running work, the quota may have no room for all their startup checks. A check that gets no room fails, and Kubernetes starts that worker again.
- **A review waits in the line of its own run worker,** also when another one is free. Builds, checks, specifications and plans go to a worker with room.
- **A run worker that has finished its drain takes no delivery any more.** Another run worker has four seconds to take it first, or half of the time that is left when that is less; longer after an earlier permit of the same delivery went back as `publisher_not_ready`. Else it gives the permit back, and the orchestrator sends another about a minute later. When no run worker is up at that moment, the item stops with `publication_permit_expired`.

On Docker, Compose runs one run worker for each host. Raise its slots first. When one machine is not enough, add a second one: the next section.

### A second Docker host

A second machine with Docker can run a run worker of its own. The two share the work. All other parts stay on the first host. **You need this only when one machine is too small.** A normal installation opens no new port.

**This was tried with two Docker hosts on one PC, and not with two machines.** The network between them was a plain one, so WireGuard was not tried. A start script made the firewall rules before Docker, so systemd was not tried either: not `wg-quick@wg0`, not `spire-ports.service`, not the lines of step 2, point 6. No model was called (docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md). What is open: docs/UNVERIFIED.md, "The host of a finished build".

**Only for the normal Docker service of each machine, which runs as root.** Do not use this guide with rootless Docker, with Podman, or with a Docker daemon on another machine (`SPIRE_RUN_DOCKER_HOST`). Its firewall rules do not see the containers there, so the code of a run would reach the broker.

Know this before you begin:

- **The second host gets the main keyset and the owner of the database.** Whoever is root there can read each stored token and key. Use a machine that you trust as much as the first one.
- **The database and the broker have no TLS, and the broker has no password.** So the two hosts need a private network. A VPN such as WireGuard encrypts it. Never open these ports on a public address.
- **The containers of the runs must not reach these ports.** A check runs code that a model wrote. From the broker it could read findings, give orders to the run workers and forge results. A private network does not stop that, because these containers are on the two hosts.
  One firewall rule on each host does. Step 2 makes them, before step 3 opens the ports. **Do not leave them out.**
- **A finished build stays on the disk of the host that made it,** with "Disk" selected in Settings → General → Build storage. While that host is off, its builds wait. With an S3 store, each Docker host can read each build after its upload, also while the disk is still there.
  The store must answer from Docker's default bridge on **both** hosts ("Build storage", below).

This guide is for two Linux hosts, `deploy/compose.ghcr.yml` and the published images. Docker Desktop was not tried. In the commands `10.77.0.1` is the first host and `10.77.0.2` the second one. Use your own addresses, IPv4 only.
On the second host each Docker command has `sudo`. On the first host, run the `docker compose` commands as you always do.
If you use `deploy/compose.socket.yml`, add it to each command of the first host, as always.

**Before step 1, look at Docker on both hosts.** Install Docker Engine 28.0 or later with the Compose plugin on the second host now. Then run this on each host:

```bash
sudo docker info --format '{{.ServerVersion}} {{.SecurityOptions}}'
sudo docker compose version
ls -l /var/run/docker.sock
grep -E '^SPIRE_RUN_DOCKER_(HOST|SOCKET)' deploy/.env   # on the first host only
```

The version must be 28.0 or later: with an older one the run worker starts, and each run fails. The word `rootless` must not be there. The socket must belong to `root`. The last command must print nothing, or only `/var/run/docker.sock` as the value. With another value the runs of the first host may not be on this Docker, and then the guide is not for you.

**Step 1. Bring the first host to one fixed version.** Every run worker and the orchestrator need the version after v0.6.1, before the second host exists.

1. Open `deploy/.env` on the first host. Set `SPIRE_VERSION` to a release version, or to a `sha-<short>` tag. Do not use `edge`: each host pulls it one time only, so the two hosts would run different images.
   Take the folders `deploy/` and `infra/` of this repository from that same version too: the tag, or the commit of the `sha-` tag. Keep your `deploy/.env` and each file of your own. `compose.shared.yml` and `compose.worker.yml` are new after v0.6.1, and an older `compose.ghcr.yml` does not pass the new settings `SPIRE_RUN_HOST_ID` and `SPIRE_FACTORY_HOST_WAIT`.
2. Update as always: let the run worker drain first ("Let the run worker finish before you update or restart it", above), and then:

   ```bash
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory up -d
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory logs run-worker | grep "makes its run units"
   ```

   You must see `this worker makes its run units on the host docker:...`. Write that name down.
3. An agent image that you built yourself is on the first host only. Push it to a registry, and name it from there in `SPIRE_FACTORY_AGENT_IMAGE_CODEX`, `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE` or `SPIRE_FACTORY_TOOLCHAIN_IMAGES`. The same goes for the images in `SPIRE_PUBLISHER_IMAGE`, `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE` and `SPIRE_RUN_EGRESS_IMAGE`, when you set one. For a private registry set the three `SPIRE_RUN_REGISTRY_*` values on both hosts.

**Step 2. Make a private network, and close it for the runs.** For a network that you have already, see the end of this step. With WireGuard on Debian or Ubuntu:

1. On both hosts, make a key pair. The last command prints the public key:

   ```bash
   sudo apt install wireguard iptables
   sudo sh -c 'umask 077; wg genkey > /etc/wireguard/private.key'
   sudo sh -c 'wg pubkey < /etc/wireguard/private.key'
   ```

2. On the first host, write `/etc/wireguard/wg0.conf`. Open UDP port 51820 for the second host in the firewall:

   ```ini
   [Interface]
   Address = 10.77.0.1/24
   ListenPort = 51820
   PreUp = iptables -t raw -I PREROUTING ! -i %i -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP
   PostUp = wg set %i private-key /etc/wireguard/private.key
   PostDown = iptables -t raw -D PREROUTING ! -i %i -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP

   [Peer]
   PublicKey = <public key of the second host>
   AllowedIPs = 10.77.0.2/32
   ```

   The `PreUp` line is the rule of this host: only what comes out of the tunnel may reach the two ports. No container of this host may, on any network of Docker, and no machine of another network either.
3. On the second host, write the same file with these values:

   ```ini
   [Interface]
   Address = 10.77.0.2/24
   PreUp = iptables -t raw -I PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP
   PostUp = wg set %i private-key /etc/wireguard/private.key
   PostDown = iptables -t raw -D PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP

   [Peer]
   PublicKey = <public key of the first host>
   Endpoint = <public address of the first host>:51820
   AllowedIPs = 10.77.0.1/32
   PersistentKeepalive = 25
   ```

   `spire-worker` is the network of the run worker, by the name that `compose.worker.yml` gives it. It does not exist yet, and that is fine. Every other container of this host is kept away.
4. On both hosts: `sudo systemctl enable --now wg-quick@wg0`. Then `ping -c 3 10.77.0.1` on the second host must get three answers.
5. On both hosts, this must print one line that ends with `-j DROP`:

   ```bash
   sudo iptables -t raw -S PREROUTING | grep 34792
   ```

   **Do not go on without it.** The rule comes and goes with the tunnel. It is made before the tunnel is, so after a restart there is no time in which the way is open: without the tunnel the first host does not have the address, and the second one has no way to it.
6. On the first host, Docker must start after the network, or it cannot open the ports after a restart of the machine. Run `sudo systemctl edit docker`, add these lines and save:

   ```ini
   [Unit]
   After=wg-quick@wg0.service
   Wants=wg-quick@wg0.service
   ```

**With a private network that you have already,** you need the same two rules, and they must be there before Docker starts. On each host write `/etc/systemd/system/spire-ports.service`. In both rules replace `<allowed>`: on the first host with the interface
of the private network (`ip -br address` shows it), on the second one with `spire-worker`. Replace `10.77.0.1` with the address of the first host:

```ini
[Unit]
Wants=network-pre.target
After=network-pre.target
Before=docker.service

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/usr/sbin/iptables -t raw -I PREROUTING ! -i <allowed> -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP
ExecStop=/usr/sbin/iptables -t raw -D PREROUTING ! -i <allowed> -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP

[Install]
RequiredBy=docker.service
```

Then run `sudo systemctl daemon-reload && sudo systemctl enable --now spire-ports`, and do the check of point 5. Docker does not start when the rule cannot be made. Every machine in that network still reaches the ports, so nobody else may be in it.
The two lines with `network-pre.target` put the rule after the tools that load saved firewall rules at a start. Without them such a tool can remove it.

When a service on the first host makes the private address (Tailscale, OpenVPN or another VPN), do point 6 too, with the name of that service in place of `wg-quick@wg0.service`. Without it Docker can start before the address is there. Then the broker and the database do not start, and the whole installation is down.

**Step 3. Open the first host to the second one.**

| Port | What | Opened by |
|---|---|---|
| 34792 | the broker (Redpanda) | `compose.shared.yml`, on the private address only |
| 34732 | the database | `compose.shared.yml`, on the private address only |
| 34767 | the bundled Keycloak | the normal Compose file, on **every** address, for the browsers of your operators. With an identity provider of your own the second host needs that one instead |

34767 is the value of `SPIRE_KEYCLOAK_PORT`. When `deploy/.env` has another number, use that one in points 6 and 7.

1. Add two lines to `deploy/.env`. The second number is at least the number of run workers. A topic never gets fewer again:

   ```bash
   SPIRE_SHARED_ADDRESS=10.77.0.1
   SPIRE_RUN_TOPIC_PARTITIONS=2
   ```

2. Look at the address before anything stops. This opens no port:

   ```bash
   docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env run --rm shared-address
   ```

   It must print `OK: the broker and the database open on 10.77.0.1 only.` The address must be the one after `-d` in the rule of step 2, point 5. The check cannot see the firewall, so compare the two yourself.
   `REFUSED` says what is wrong: a public address, `0.0.0.0`, no IPv4 address, or a value of your shell in place of the one in `deploy/.env`. Each `up -d` with this file does the same check first. When it refuses, the broker and the database do not start, and the installation is down until the address is right. Compose then says only `service "shared-address" didn't complete successfully`: the reason is in `... logs shared-address`. **Never use `--no-deps` with this file:** it skips the check and can open the ports on every address.
3. **Drain the run worker first.** This step makes the broker, the database and the run worker new, so everything stops for about a minute. The `stop` is there because an orchestrator or a run worker that lives through a restart of the broker can read nothing more and still look healthy (artyomsv/code-spire#749). The review worker (`worker`) is stopped too, as a precaution: this fault was not seen in it:

   ```bash
   docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env --profile factory stop orchestrator worker run-worker
   docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env --profile factory up -d
   docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env --profile factory ps
   ```

   You must see `10.77.0.1:34792->19092/tcp` for the broker and `10.77.0.1:34732->5432/tcp` for the database. "Cannot assign requested address" means that this host does not have the address.
   In the column `STATUS`, `orchestrator`, `worker` and `run-worker` must not be up longer than `redpanda`. When one is, it did not restart: run the `stop` and the `up -d` again.
4. The log of the run worker must name at least as many partitions as you will have run workers: `docker compose ... logs --since 10m run-worker | grep "reads partitions"` ends with `reads partitions [0, 1] of cs.run-commands`, for example. More numbers are fine: a topic keeps the partitions that it had.
5. From now on use both `-f` in **every** command on this host. Without the second one Compose closes the two ports, and the second host stops working.
6. On the second host, each of these three must print `open`:

   ```bash
   for port in 34792 34732 34767; do timeout 3 bash -c "</dev/tcp/10.77.0.1/$port" && echo "$port open"; done
   ```

7. Now look from a container, as a run would. Run this **on both hosts**:

   ```bash
   sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo "$port OPEN"; else echo "$port closed"; fi; done'
   ```

   On each host you must see these three lines:

   ```text
   34767 OPEN
   34792 closed
   34732 closed
   ```

   - **34767 is there to test the check.** It is the bundled Keycloak, which every container may reach. When it says `closed`, the container reaches nothing, and the other two lines prove nothing. With an identity provider of your own it is `closed` always. Then put a port of the first host in its place that a container of this host can open.
   - **No line, fewer lines or an error is not a pass.** The container did not run. Repair that, and do the check again.
   - **When 34792 or 34732 says `OPEN`,** go back at once: run the `up -d` of point 3 without `-f deploy/compose.shared.yml`. That makes the broker new again, so then run `docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory restart orchestrator worker run-worker`. It cuts what the run worker has in hand. Then repair the rule of that host, and begin this step again.

   Do step 2, point 5, and this check again after the first restart of each host, and after each change of the firewall. A tool that empties all tables takes the rules away without a word.

**What these rules do not close:**

- **The two hosts themselves.** Each person with a shell and each program on either host reaches the broker, not only root. So does a container with the network of the host (`--network host`). No run gets that network. Let nobody else use these two machines.
- **Containers of rootless Docker or of Podman.** Their traffic looks like that of a normal program of the host. Do not run them for people you do not trust.
- **The run worker, and any other container on its network `spire-worker`.** Never put one there.
- **Each machine that you add to the private network.**
- **IPv6.** The ports are on an IPv4 address only, so there is nothing to close. Never give an IPv6 address in `SPIRE_SHARED_ADDRESS`: the rules would not see it.
- **The bundled Keycloak** (34767). It is open to the runs in every installation.

`ufw` is no replacement: Docker writes rules of its own, and they come before those of `ufw`. The private address is no replacement either: it says where the ports are, and not who may come.

**Step 4. Prepare the second host.** It needs no copy of this repository. You looked at its Docker before step 1.

1. Make a folder on the second host: `sudo install -d -m 700 -o "$USER" /opt/spire-worker`. Only you can look into it.
2. On the first host, send the file: `scp deploy/compose.worker.yml <user>@10.77.0.2:/opt/spire-worker/`.
3. On the second host, find the group of the Docker socket with `stat -c '%g' /var/run/docker.sock`. Put the number into `/opt/spire-worker/compose.socket.yml`:

   ```yaml
   services:
     run-worker:
       group_add: ["999"]   # the number that the command printed
   ```

4. Make the file so that only you can read it, **before** a value is in it: `install -m 600 /dev/null /opt/spire-worker/.env`. Then write these values into it. Where the table says "copy", take the line of `deploy/.env` as it is:

   | Variable | Value |
   |---|---|
   | `SPIRE_SHARED_ADDRESS` | copy: the address of the **first** host |
   | `SPIRE_RUN_TOPIC_PARTITIONS` | copy |
   | `SPIRE_VERSION` | copy |
   | `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | copy |
   | `SPIRE_ENCRYPTION_KEYSET` | copy. With another keyset the worker can read nothing that is stored |
   | `SPIRE_OIDC_AUTH_SERVER_URL`, `SPIRE_OIDC_RUN_WORKER_SECRET` | copy |
   | `SPIRE_TRUSTED_PROXIES` | copy |
   | `SPIRE_RUN_CREDENTIAL_PROXY_MODE`, `SPIRE_RUN_EGRESS_MODE`, `SPIRE_RUN_REGISTRY_*` | copy, when the first host has them |
   | `SPIRE_PUBLISHER_IMAGE`, `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`, `SPIRE_RUN_EGRESS_IMAGE` | copy, when the first host has them |
   | `SPIRE_RUN_BUILD_CONCURRENCY`, `SPIRE_RUN_REVIEW_CONCURRENCY`, `SPIRE_RUN_AGENT_*` | what this machine has room for |
   | `SPIRE_RUN_HOST_ID` | leave it out. Set a name of its own for a cloned machine ("The name of the host", above) |
   | `SPIRE_RUN_DOCKER_HOST`, `SPIRE_RUN_DOCKER_SOCKET` | leave them out: the firewall rules are for the Docker of this host only |

   Do not copy the webhook keyset, the password of the gateway or the other client secrets. This host does not need them.
   A setting that a Compose file of your own gives to the first run worker, a company proxy for example, belongs in `compose.socket.yml` here too.

**Step 5. Start the second run worker.**

```bash
cd /opt/spire-worker
sudo docker compose -f compose.worker.yml -f compose.socket.yml --env-file .env --profile factory up -d
sudo docker compose -f compose.worker.yml -f compose.socket.yml --env-file .env --profile factory logs -f run-worker
```

In the log you must see:

- `this worker makes its run units on the host docker:...`, with **another** name than on the first host. The same name means a cloned machine: stop it at once, set `SPIRE_RUN_HOST_ID` and start it again.
- `run slots of this worker: ...`, with the numbers that you gave.
- `run worker ... reads partitions [...] of cs.run-commands`, with at least one number. With `[]` there are fewer partitions than run workers.

Compose names each value that is missing. When the worker starts again and again, its log names the part that it cannot reach. Look at step 3 again. When the test of step 3, point 6, says `open` and the worker still reaches nothing,
its network does not have the name of the rule: `ip -br link show spire-worker` must find it.

Then ask the database on the first host:

```bash
docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env exec postgres \
  sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT host, build_slots, partitions, seen_at FROM orchestrator.run_worker WHERE NOT is_stopped AND seen_at > now() - make_interval(secs => 90) ORDER BY host"'
```

You must see two rows with two names, each with a partition. The next factory runs then go to the host with the most free slots.
The query leaves out each run worker that gave no sign for 90 seconds. Such an old row can stay for up to 24 hours, with 0 slots and no partition. It is a run worker that was replaced and could not say that it stopped, for example in step 3, which makes the broker new too. It gets no work, and you have nothing to do.

**Updates.** Always the first host first, with its orchestrator, and with the files of the same version (step 1, point 1). Then on the second host:

1. Send the new `compose.worker.yml` (step 4, point 2), and set the same `SPIRE_VERSION` in `.env`.
2. Let its run worker drain. The command must end with 0:

   ```bash
   cd /opt/spire-worker
   sudo docker compose -f compose.worker.yml -f compose.socket.yml --env-file .env --profile factory exec run-worker spire-drain 4260
   ```

3. Run the `up -d` of step 5.

#### When a host is off

- **For a short time, do nothing.** New work goes to the other host. Reviews do that too. A check, a plan step or a retry that needs a build on the disk of the host that is off waits for `SPIRE_FACTORY_HOST_WAIT` (60 minutes).
  Then a check ends as "could not run", a plan step asks you, and a retry starts from the base. A delivery waits without a limit. The item and the bell say why. With an S3 store a build that was uploaded does not wait: the other host reads it from the store.
  One case is an exception: the store gave no answer when the other host asked for that build. Then the build waits for its own host.
- **What the host had in hand is lost.** A work item's build is reported as failed when its run worker is back, or after two hours by the other one. A review, a reply, a `/fix`, a specification or a plan is reported only when a run worker starts on that host again.
- **When the first host is off, everything stops.** It has the database and the broker. When it is back, let the run worker of the second host drain ("Updates", above) and then restart it, because after an outage of the broker it can read nothing more and still look healthy (artyomsv/code-spire#749):
  `sudo docker compose -f compose.worker.yml -f compose.socket.yml --env-file .env --profile factory restart run-worker`. When the drain does not end with 0, restart it all the same. Then `... logs --since 5m run-worker | grep "makes its run units"` must print a line.

**A host that will never come back.** Its builds on disk are lost. The rows still name it, so deliveries wait for it, and the files of its builds in a store are never deleted. These statements repair that.

1. Be sure. If this host ever starts again after this, its run worker does not know the old builds any more, and their volumes stay there. A host that only has a new name needs the statements of "The name of the host" instead.
2. Wait two hours after the host went away. Until then its open builds and deliveries have no end. The other run worker must be running, with its build lane on.
3. Open the database on the first host:

   ```bash
   docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env exec postgres \
     sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
   ```

4. Look first. `<lost>` is the name of the host, with `docker:` in front:

   ```sql
   SELECT run_id, state, stored_at IS NOT NULL AS is_in_store FROM runworker.work_run WHERE held_on='<lost>' AND released_at IS NULL
     AND NOT (state='finished' AND unit_spec IS NULL);
   ```

   When a row says `building` or `publishing`, wait some minutes and look again. The statements below leave such a row alone.
5. Run all of these together, in this order:

   ```sql
   BEGIN;
   DO $$ BEGIN
     IF EXISTS (SELECT 1 FROM runworker.run_host WHERE host='<lost>' AND seen_at > now() - interval '2 hours') THEN
       RAISE EXCEPTION 'A run worker of this host was alive in the last two hours';
     END IF;
   END $$;
   -- In a store: any other Docker host goes on with it, and removes it at the end.
   UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE held_on='<lost>' AND stored_at IS NOT NULL
     AND handoff_dropped_at IS NULL AND released_at IS NULL AND state IN ('ready','finished');
   -- On its disk only: lost.
   UPDATE runworker.work_run SET released_at=now(),release_pending=false WHERE held_on='<lost>' AND stored_at IS NULL
     AND released_at IS NULL AND state IN ('ready','finished');
   DELETE FROM runworker.work_guest WHERE host='<lost>';
   -- Its checks: without this, each start of a run worker can say that this host has a new name.
   UPDATE runworker.work_verify SET cleaned_at=now() WHERE ran_on='<lost>' AND cleaned_at IS NULL;
   UPDATE orchestrator.factory_run SET held_host=NULL WHERE held_host='<lost>';
   COMMIT;
   ```

   With the error `A run worker of this host was alive in the last two hours` nothing is changed, and the last line says `ROLLBACK`. Look at the name again: it may be the one of a host that works. Or wait until the two hours are over.
6. Look at your work items. A build in the store goes on by itself. For a lost build, a plan step asks you, and a retry starts from the base. A delivery of a lost build ends soon with `publication_permit_expired`, and its item stops: start that ticket again.
7. Look for runs that nobody will end. This list has only runs that a run worker took more than ten minutes ago, with no sign of life since then, and that no living run worker has in its hands. It does not ask for the host: for a review or a reply nothing may say which host had it. Run both statements, and run them again five minutes later in the same `psql`. A run that is there only once is not dead: its result was still on its way:

   ```sql
   CREATE OR REPLACE TEMP VIEW dead_run AS
     SELECT r.run_id, r.kind, r.status, r.review_id, r.work_item_id, c.claimed_at
       FROM orchestrator.factory_run r JOIN runworker.run_claim c ON c.run_id=r.run_id AND c.slot='execute'
      WHERE r.status IN ('queued','running','dispatch_uncertain') AND c.claimed_at < now() - interval '10 minutes'
        AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l
                         WHERE l.run_id=r.run_id AND l.preserved_at IS NULL AND l.heartbeat_at >= now() - interval '10 minutes')
        AND NOT EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)
                         WHERE h.hold_id=r.run_id AND h.is_held AND w.seen_at >= now() - interval '10 minutes');
   SELECT * FROM dead_run ORDER BY claimed_at;
   ```

   **A run on the list can still work on a host that lives,** when the run worker there was restarted without a drain. So look on each living Docker host first: `sudo docker ps -a --filter label=dev.codespire.runId=<run>`. When it prints a container, do not end the run and do not start the work again. The run worker of that host reports the run when its agent ends, or stops the agent after its time limit (30 minutes, or your `SPIRE_FACTORY_WALL_CLOCK_SECONDS`, counted from when the run worker finds it). Then run the list again. Only a run that is on the list both times, and has no container on a living host, is dead. It is never started again.

   **Leave a run that is not on the list:** the other host has it, or starts it when it has room. With the status `dispatch_uncertain` this is not sure, and the bell names the run. Look in this order:

   - Run `docker compose -f deploy/compose.ghcr.yml -f deploy/compose.shared.yml --env-file deploy/.env exec redpanda rpk group describe spire-run-worker`, or `spire-run-worker-reviews` for a review or a reply. While a partition has a `LAG` that is not 0, the command can still be in the line: wait.
   - When each `LAG` is 0, run `SELECT claimed_at FROM runworker.run_claim WHERE run_id='<run>' AND slot='execute';`. With a row, a run worker took the run: leave it, and look at the list again later.
   - With no row, no run worker got it: `POST /api/runs/<run>/dispatch-resolution` with `{"neverRan": true}` ends the wait.

   What to do with a dead run, by its kind:

   - `REVIEW`, `RECONCILE`: press Stop on the review, and then Re-run.
   - `FOLLOWUP`: the answer to a reply on a pull request. It never comes, so write the reply again. Then end the run with the `UPDATE` below. The review can say that the bot is answering until its next round.
   - `SPEC`, `PLAN`: the item waits for ever. Open a new ticket for the work and close the old one.
   - `BUILD` with a `work_item_id`: do nothing. The other run worker reports it after the two hours of point 2.
   - `FIX`, or a `BUILD` with no `work_item_id`: it can have pushed before the end, so look at the branch first. Then end it. Until you do, a `/fix` also blocks the automatic fixes of its pull request:

     ```sql
     SET search_path TO orchestrator;
     UPDATE orchestrator.factory_run SET status='failed',failure_cause='SANDBOX_LOST',failure_detail='The host is gone',ended_at=now()
       WHERE run_id='<run>' AND status IN ('queued','running','dispatch_uncertain')
         AND EXISTS (SELECT 1 FROM dead_run d WHERE d.run_id=factory_run.run_id);
     ```

     Run both statements together, for each run, in the `psql` that has the list: without the first one the second fails with `relation "work_phase_attempt" does not exist`, and the run stays open. It must say `SET` and then `UPDATE 1`. `UPDATE 0` means that the run is not on the list any more. `relation "dead_run" does not exist` means that this is a new `psql`: run the list again.

These statements were tried once, with a second host that was killed and one run by hand on it. In point 5, the first statement and the one for `work_guest` found no row in that try. The question for a host that is alive, the statement for `work_verify`, the list of point 7 and the `UPDATE` with that list came later: only a test runs them. The two hours of point 2 were not waited, and no review, reply, `/fix`, specification or plan was on that host.

#### Back to one host

1. Run the `SELECT` of "A host that will never come back", point 4, with the name of the second host. With "Disk", first let each item in it end whose build still needs a check, a later plan step or a retry, or stop the item. Only this host can do that work.
   Then let the run worker on the second host drain: the command of "Updates". It must end with 0.
2. Set `SPIRE_RUN_BUILD_LANE=off` in `/opt/spire-worker/.env` and run the `up -d` of step 5 again. This host now gets no new build, and it still delivers and cleans up the builds that it has.
3. Approve the deliveries that wait, or stop their items. Run the `SELECT` again to see what is left. A check or a plan step that you find now waits 60 minutes and then asks you: set `SPIRE_RUN_BUILD_LANE=on` again until it is done. With S3, a row with `is_in_store` needs nothing more from this host after about an hour.
4. When no row is left, ask for what this host made for builds of the **first** host: a check or a delivery of a build in the store. `<second>` is the name of the second host:

   ```sql
   SELECT run_id FROM runworker.work_guest WHERE host='<second>';
   ```

   Its run worker removes these containers, and one can have the token of your forge. So wait until no row is left. A row that stays for more than ten minutes has a reason in the log of that run worker: `was not removed`.
5. Now let the run worker drain once more, because it still took reviews: the command of "Updates". It must end with 0. Then this must print nothing:

   ```bash
   sudo docker ps -a --format '{{.Names}} {{.Labels}}' | grep 'dev\.codespire'
   ```

   When it prints a container, wait ten minutes and look again: the run worker still cleans up after a drain. Then stop it: `sudo docker compose -f compose.worker.yml -f compose.socket.yml --env-file .env --profile factory down`. The build of a stopped item stays for 7 days (`SPIRE_RUN_HELD_RETENTION`).
   If you do not want to wait, run the `down` now, and do all of "A host that will never come back", with its two hours. Its statements remove nothing on this host, so also remove what the runs left here. This deletes the finished builds on its disk:

   ```bash
   sudo docker ps -aq --filter label=dev.codespire.runId | xargs -r sudo docker rm -f
   sudo docker ps -aq --filter label=dev.codespire.signInId | xargs -r sudo docker rm -f
   sudo docker volume ls -q --filter label=dev.codespire.runId | xargs -r sudo docker volume rm
   ```

6. On the first host, drain the run worker, and then run these **without** `-f deploy/compose.shared.yml`. The `stop` is needed: Compose makes only the broker and the database new, and a drained run worker takes nothing until it starts again.

   ```bash
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory stop orchestrator worker run-worker
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory up -d
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory ps
   docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory logs --since 10m run-worker | grep "reads partitions"
   ```

   In `ps` the two ports must be gone, and `orchestrator`, `worker` and `run-worker` must not be up longer than `redpanda`. The last line of the log must name every partition of the topic: they stay, and one run worker reads them all now. `docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env exec redpanda rpk topic describe -p cs.run-commands` prints one row for each. Then remove `SPIRE_SHARED_ADDRESS` from `deploy/.env`.
7. **After** the two ports are gone, take the network and the rules away, on both hosts: `sudo systemctl disable --now wg-quick@wg0`, or `sudo systemctl disable --now spire-ports` for a network of your own. On the first host, take the two lines of step 2, point 6, out again with `sudo systemctl edit docker`, also when they name another service.
8. Delete `/opt/spire-worker/.env`: it has the keyset. If somebody else can have read it, change the password of the database and the keys that you stored.

#### A broker, a database or an identity provider of your own

`compose.shared.yml` is not for them. `compose.worker.yml` builds the two addresses from `SPIRE_SHARED_ADDRESS`, so write a small file of your own beside `compose.socket.yml` that sets `QUARKUS_DATASOURCE_JDBC_URL` and
`KAFKA_BOOTSTRAP_SERVERS` for `run-worker`. With TLS, `?sslmode=verify-full` belongs at the end of the database address, and the settings of the Kafka client go in as `KAFKA_...` variables. **TLS and logins to the broker were never tried with Code Spire.**
Both hosts must reach your identity provider under the name in `SPIRE_OIDC_AUTH_SERVER_URL`.

### The run worker on Kubernetes (reviews, specifications, plans and fixes)

Since M5 slice 1 the chart can deploy the run worker with a Kubernetes runtime, **off by default**
(`runWorker.enabled: false`; the off render equals the render without the feature). It runs harness reviews as units of two pods in a separate run namespace. Slice 1 exercises first reviews of same-repository pull requests only; re-reviews, replies and fork pull requests on this arm are slice 4. Since 2026-12-17 it
also runs the factory's specification and plan runs (live-proven on a local kind cluster), and `/fix` and manual runs (live-proven on a local
kind cluster with a stand-in agent, not yet with a model; docs/factory/M5-K8S-FIX-ACCEPTANCE.md). Since 2026-12-18 it runs a work item's first build too, holds it until you approve, and checks it with the repository's check commands (verify): a build that passes is pushed and gets its pull request. The check commands have **no internet access** on Kubernetes while the repository has no internet setting, so a command that downloads packages fails there: choose a list of hosts or Open under Repositories → Factory → What it may open, and the checks download through a web proxy pod of their own (behind a corporate proxy that choice is refused, and the check shows as "could not run"). Since 2026-12-19 a later plan step, a retried build and a land fix run there too (Retry build live-proven on a local kind cluster with a stand-in agent, docs/factory/M5-K8S-CONTINUED-ACCEPTANCE.md): the new build's clone reads the disk of the build before, and both of its pods are scheduled on the node that can mount that disk, so with storage that is tied to a node that node needs room for them. Two run workers may work in one run namespace, and a deploy makes that happen ("A deploy waits for running work", above). You can also have several all the time ("Several run workers", above). Merging a pull request is the orchestrator's call to the forge and needs no run worker.

**A run that pushes needs a disk.** It keeps the agent's work on a claim of its own (`runWorker.runs.disk`, 2 GiB, the
cluster's default storage class) until a publisher pod has pushed it, and the claim goes with the run. Name the class in `runWorker.runs.disk.storageClass`
on a cluster with no default class or with two: with two, a claim gets the newer one, which may not be the one you mean
(`kubectl get storageclass` marks them). When no class is named, the run worker's startup check makes one small claim,
reads the class the cluster gave it, removes the claim, and writes the class to its log (field `storageClass`). On a
cluster that gives none it logs a warning and starts all the same: reviews, specifications and plans need no disk, but
`/fix` and builds will find none there. A zonal class should bind `WaitForFirstConsumer`. A claim
that cannot bind ends the run after about 11 minutes (the start, seal and init timeouts together) with the scheduler's reason. A claim is deleted only once its pod is gone,
and a class with the reclaim policy `Retain` keeps the volume and the code on it: use one with `Delete`.

**A work item's build keeps its disk for longer.** The build ends at a checkpoint. Then nothing of it is left in the run
namespace but a ConfigMap and its claim: no pod, no Secret, no policy. The claim stays while the build waits for a decision,
and for `runWorker.runs.heldRetention` (7 days; `0` keeps it for ever) after a build that failed, was replaced, or whose
ticket was closed or taken over by a person. A build that you stop at a gate, or whose item fails or is no longer
selected, is ended too and then counts the same time; the orchestrator tells the run worker so for an hour. A build
whose run worker read nothing in that hour keeps its claim; closing its ticket tells the run worker again, for another hour. With S3 selected (["Build storage"](#build-storage)) a build that is in the bucket has no claim: it is deleted when
the build is ready, and only the ConfigMap stays. So size the quota for the builds on disks that may
wait or fail within that time, plus the `/fix` runs at work: the default is 13 claims and 26 GiB, and a full quota refuses
`/fix` and new builds (`kubectl get pvc -n <run namespace> -l dev.codespire/publication-hold` lists the builds' claims).
**Which storage class.** Network storage (Longhorn, a cloud's block storage) lets a waiting build outlive its node: the next
pod starts on another node and waits some seconds for the volume to move. Storage on a node's own disk (k3s's
`local-path`) works too, with two limits: the build is lost with its node (the approval then ends with `HANDOFF_LOST`,
and the item is built again), and the size is not enforced. No two pods ever need one claim on two nodes at once, so
`ReadWriteOnce` is enough on every class. Proven live with Longhorn and with DigitalOcean block storage
(docs/factory/M5-K8S-FACTORY-ACCEPTANCE.md); the publisher image must be this release's, because an older one cannot
prepare a build's checks on a new block volume. The retention applies on Docker too (`SPIRE_RUN_HELD_RETENTION`): after the upgrade the run worker
removes the kept workspaces of builds that ended more than 7 days ago.

**A delivery's permit lasts 300 seconds with the chart's run worker** (`factory.publicationPermitSeconds`; 30 without
it). That is the time from your approval's delivery to the publisher pod's push: the pod's start, its disk and its
clone. A delivery that stops with `publication_permit_expired` needs more; the most is 3600. A push may still land
this long after an item was stopped.

**Slow storage.** A volume that must attach to a node (network or block storage) adds its attach time to every pod that
mounts a build's disk. When units end with "did not start" on such storage, raise the waits through
`runWorker.extraEnv`, and keep these numbers in step: `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` (300 s) and
`SPIRE_RUN_K8S_SEAL_DEADLINE` (60 s); `runWorker.startupSeconds`, at least 120 plus those two; the record age of the
control channel (`MP_MESSAGING_INCOMING_RUN_CONTROL_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`, 1,800,000), at least
the start timeout, the seal deadline, `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` (600 s) and 5 minutes together; and
`factory.publicationPermitSeconds`, which must cover a publisher pod's start, attach, seal, clone and push. The run
worker refuses to start, and says which number, when a record age is too low for the waits. The record age of the build lane
(`MP_MESSAGING_INCOMING_RUN_COMMANDS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`, 6,300,000) needs this sum:
the longest run (`SPIRE_RUN_MAX_WALL_CLOCK_SECONDS`), five times the start timeout, four times the seal deadline, twice the publish timeout,
twice `SPIRE_RUN_K8S_INIT_TIMEOUT` (300 s), and 633 seconds. That is 5,973 s at the defaults. The gate of a build is in it two times, because it may be made a second time.
A longer `SPIRE_RUN_RESULT_ACK_SECONDS` than 30 adds to it. Raise `runWorker.drainSeconds` with the same limits: it needs the same sum. The default is 6,000 s.
The record age of the review lane (`MP_MESSAGING_INCOMING_REVIEW_RUNS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`, 3,900,000) must cover the longest review, 3,750 s at the defaults.

**Looking after builds on the cluster.** In the run namespace a build is a ConfigMap `unit-<id>` (its anchor) and a
claim `unit-<id>-handoff`; pods, Secrets and policies exist only while something runs. A build that is in the bucket has only its ConfigMap.
To see every build that waits, also those in the bucket:
`SELECT run_id, stored_at FROM runworker.work_run WHERE state = 'ready' AND released_at IS NULL`.

| To see | Command |
|---|---|
| builds that wait on a disk, with their age | `kubectl -n <run namespace> get pvc -l dev.codespire/publication-hold` |
| every claim, with its unit and what it is for | `kubectl -n <run namespace> get pvc -L dev.codespire/unit,dev.codespire/role` |
| the run of a unit | `kubectl -n <run namespace> get configmap unit-<id> -o jsonpath='{.metadata.annotations.dev\.codespire/run-id}'` |
| how full the quota is | `kubectl -n <run namespace> describe resourcequota spire-run-units` |
| what runs now | `kubectl -n <run namespace> get pods` |

| The run or the item says | It means | Do |
|---|---|---|
| `quota_exceeded` in a run's failure | the quota has no room for another claim or pod | let waiting builds finish; free the claim of a stopped one (below); raise `runWorker.runs.quota`; lower `heldRetention`. Then start the work again |
| `runtime_quota_full` at the verify gate | the same, for the checks of a build | the same, then Retry build |
| `HANDOFF_LOST` | the build's disk is gone (its node on node-bound storage, or a deleted claim) | the item is built again; use network storage |
| `CHECKPOINT_MISSING` | a plan step could not read the build before it; or a delivery found that the object is gone from the bucket | after a plan step, Retry build starts from the base. After a delivery nothing is built again by itself: the run fails with `PUBLISHER_FAILED`, with this word in its detail, and the item stops with `publication_failed` until you act. Readmit builds it again from the base |
| `verify_could_not_run` | the checks could not start; only the run worker's log names why | read that log, then Retry build |
| `check_image_unavailable` | the image of a check with its own tools could not be made, saved or pulled, or no run worker that can read the build is new enough to make it. In the first case the run worker's log has the name of the fault. In the second the check was never sent, and only the orchestrator's log says so | test the registry under Settings → Image registries (this tests the orchestrator, not the run worker or a node); check that the run worker reaches `ghcr.io` and `pkg-containers.githubusercontent.com`; update every run worker; then Retry build |
| `publication_permit_expired` | the publisher pod did not push in time, or the run worker that made the delivery died | look at the branch first: the push may have landed. When it did not, raise `factory.publicationPermitSeconds`; see Slow storage |

**Checks with tools and private images.** A person picks the tools of each check under Repositories → Factory → How it builds. The release names 12
(deploy/tools/README.md), as images on `ghcr.io`. The run worker copies them from there with no login, so it must be able to reach `ghcr.io` and `pkg-containers.githubusercontent.com` over HTTPS. It uses no HTTP proxy for this. Update the orchestrator and every run worker before
somebody picks a tool (docs/HISTORY.md, "Tools of each check in the build setup"). Checks ran with the published images on 2027-01-01, on amd64 only
(docs/factory/CHECK-TOOLS-ACCEPTANCE.md).

When the checks of a build have their own tools, their pod names a pull login of its own: that of the
selected image registry. It is for the images with tools. On Kubernetes such a registry is necessary: select one under **Settings → Image registries**. The pod also names the `imagePullSecrets` of the run namespace's default service account, as every
other pod of a run has them, so a private agent image or a private publisher image is pulled as before. On Docker those keep the login of `SPIRE_RUN_REGISTRY_*`.

A claim of a build that can no longer be published is removed by the run worker after `heldRetention`. To free one
sooner, delete its anchor, and the claim goes with it: `kubectl -n <run namespace> delete configmap unit-<id>`. Never
delete the anchor of a build that waits for your decision: its approval would end with `HANDOFF_LOST`.

**With only a Kubernetes run worker,** a ticket gets a specification, a plan, a first build and its verify, and all are
paid for. A build that passes is pushed and gets its pull request. After a failed check both Retry build and Stop work, and a plan's later steps run.

**With a Docker run worker beside it,** switch the Kubernetes one's build lane off:

| Run workers | `runWorker.buildLane` (`SPIRE_RUN_BUILD_LANE`) | What runs where |
|---|---|---|
| Kubernetes only | `"on"` (default) | specifications, plans, builds and `/fix` on Kubernetes |
| Kubernetes and Docker | `"off"` on the Kubernetes one | specifications, plans, builds and `/fix` on Docker; reviews on either |

Left `"on"`, the two share the build lane: a build is kept where it ran. An arm that gets a later step, a retry or a check
of a build of the other arm starts nothing and gives it back. It is then sent to the arm that has the build, and waits
while that arm is full or away. With `"off"` and no Docker worker, a build waits in the queue and nothing
refuses it. Quote the value: a bare `off` is YAML's `false`, and the render fails. Both workers also need their agent
images from a registry: the Kubernetes one reads image labels there, and would report one that only the Docker host has
as missing.

There is no Docker socket anywhere in the chart. Topology and reasons:
docs/factory/RUN-TOPOLOGY.md §6B.3 and ADR-052.

**Live-proven for first reviews** in a homelab namespace and on `spired.dev` (docs/factory/M5-SLICE2-ACCEPTANCE.md), and for
first reviews, re-reviews, replies and a fork on a local kind cluster (docs/factory/M5-SLICE3-ACCEPTANCE.md and
M5-SLICE4-ACCEPTANCE.md). On DOKS only the startup self-check has run. What is still open is in `docs/UNVERIFIED.md`, the "Harness reviews on Kubernetes" entries.

What the chart renders when enabled:

- A **run namespace** (`runWorker.runs.namespace`, required, never the release namespace) with the label
  `pod-security.kubernetes.io/enforce: restricted` and a `default-deny` policy. Set `runWorker.runs.createNamespace:
  false` to use one that exists; then put the label on it yourself. Each unit adds two policies and removes them.
- A **ResourceQuota** `spire-run-units` in the run namespace (`runWorker.runs.quota`; every key is required, an
  empty one fails the render). The default is sized for `reviewConcurrency: 2` and `buildConcurrency: 1`, each slot twice because of the drain: one unit at its limits is about
  4 CPUs and 4.8 GiB (unit pod 2.5 CPUs / 4.5 GiB, proxy pod 1.5 CPUs / 320 MiB), and the run worker's self-check
  adds four small pods (0.5 CPU / 256 MiB each at their limits) at every start, and a
  seat sign-in adds one pod while it runs (requests about 300m / 640 MiB, limits 1.5 CPUs / 1 GiB). A run whose
  agent may open the web has one more pod (0.5 CPU / 256 MiB). So 6 units, the
  self-check and a sign-in fit in 27 pods, 32 CPUs and 35 GiB of limits. Claims are counted too: 13 of them and 26 GiB
  (`persistentvolumeclaims`, `requests.storage`); raise the second with `disk.size`. **Raise the quota with
  `reviewConcurrency` and `buildConcurrency`** ("Several builds at a time", above), in a values file or with
  the dot escaped: `--set 'runWorker.runs.quota.limits\.cpu=41'`. An unescaped `--set runWorker.runs.quota.limits.cpu`
  makes a nested map, and the render fails naming the key rather than ignore it.
- A **startup probe** on the run worker of `runWorker.startupSeconds` (default 480). The run worker's HTTP port
  opens only after its cluster self-check returns, which may take the unit start timeout plus the seal deadline
  (`SPIRE_RUN_K8S_UNIT_START_TIMEOUT` 300 s + `SPIRE_RUN_K8S_SEAL_DEADLINE` 60 s) after a JVM start of up to
  120 s. Raise `startupSeconds` with either of those two.
- A run worker Deployment (`runWorker.replicas`, one by default), Service and ServiceAccount in the release namespace, and a **Role and
  RoleBinding in the run namespace only**: `pods` create, get, list, watch, delete; `pods/log` get; `configmaps`
  create, get, list, patch, delete; `configmaps/finalizers` update; `secrets` create and delete (no get, list or
  watch); `networkpolicies` create, list, delete; `persistentvolumeclaims` create, list, delete. No `pods/exec`, no cluster-wide role.
- A **PodDisruptionBudget** `spire-run-worker` (`policy/v1`) in the release namespace, also with one run worker: it lets one ready run worker be missing, and one that is not ready may always go ("Several run workers", above).
- `factory.agentImages`, a map from harness name to agent image, rendered as `SPIRE_FACTORY_AGENT_IMAGE_<NAME>` on
  the orchestrator, so a new harness is a value and not a template. A name with no value (`codex` by default) is the
  registry's `spire-agent-<name>` at the chart's tag when the run worker is enabled, because this arm refuses an image
  with no version; an image you set wins, and `null` renders nothing for that name.
- `factory.toolchainImages`, a map from harness name to name to image, rendered as `SPIRE_FACTORY_TOOLCHAIN_IMAGES` on the
  orchestrator: the agent images with a toolchain that a repository may choose ("Builds that compile Java", above). A name with no
  value is the registry's `spire-agent-<harness>-<name>` at the chart's tag when the run worker is enabled, and is left out when that tag
  is `latest`. A changed list restarts the orchestrator.

To turn it on:

1. Make `SPIRE_OIDC_RUN_WORKER_SECRET` in the main Secret (the table in "Install on any cluster", step 3). The
   production realm template has a `spire-run-worker` client for it (step 4: press **Regenerate**, as for the
   others). The dashboard does not route `/rw` yet, so the client exists for the run worker's own sign-in
   configuration; there is no run worker page behind the dashboard.

   **A realm made before the run worker** has no `spire-run-worker` client, and a realm file cannot be
   imported again into it. Make the client by hand, in the Keycloak admin console of that realm:

   1. **Clients → Create client.** Client type `OpenID Connect`, Client ID `spire-run-worker`. Next.
   2. **Capability config.** Client authentication **On**. Authorization Off. Authentication flow: Standard
      flow **On**; Direct access grants, Implicit flow, Service accounts, OAuth 2.0 Device Authorization Grant
      and OIDC CIBA Grant **Off**. Next.
   3. **Login settings.** Valid redirect URIs `https://<host>/rw/auth/callback`, Web origins `https://<host>`
      (the host the browser uses). Save.
   4. **Client scopes → `spire-run-worker-dedicated` → Configure a new mapper → Audience.** Name `audience`,
      Included Client Audience `spire-run-worker`, Add to access token **On**, Add to ID token **Off**. Save.
      The other three clients carry the same mapper for their own Client ID.
   5. **Credentials → Regenerate**, and copy the Client Secret.
   6. Add it to the main Secret, without the value on the command line history or in a file:

      ```bash
      read -rsp 'spire-run-worker client secret: ' OIDC_RW; echo
      kubectl -n <namespace> patch secret <main Secret> --type=merge \
        -p "{\"stringData\":{\"SPIRE_OIDC_RUN_WORKER_SECRET\":\"$OIDC_RW\"}}"
      unset OIDC_RW
      ```

      The value is briefly in the `kubectl` process arguments on this machine. Check the key exists, not its
      value: `kubectl -n <namespace> get secret <main Secret> -o jsonpath='{.data}' | grep -o SPIRE_OIDC_RUN_WORKER_SECRET`.

   The client must match `deploy/keycloak/realm-spire-production.json`; if the two differ, the file wins.
2. Set `runWorker.enabled: true` and `runWorker.runs.namespace`, and pin the unit images: they default to the
   chart's `appVersion`, which is `edge` for this repository's chart, and the registry reader refuses `latest` and
   an untagged name. Set `image.tag`, or each of `runWorker.images.{publisher,modelProxy,egressProxy}` and the
   entries of `factory.agentImages`, to a release version or a digest. A released chart needs none of this: its
   `appVersion` is the release.
3. Check the cluster against the list below. The run worker fails every run loudly when a check fails; it never runs
   a unit with the network open.

A cluster must have:

- **Kubernetes 1.29 or later.** The publisher is a native sidecar.
- **A network plugin that enforces `NetworkPolicy`, egress included.** Each pod proves it at start (the seal). k3s
  with flannel and kube-router enforces it; a cluster that does not makes every run fail with
  `network_policy_not_enforced`.
- **Cluster DNS answerable by pods labelled `k8s-app=kube-dns` in `kube-system`,** or set
  `runWorker.runs.dns`. **NodeLocal DNSCache** (an address such as 169.254.20.10) is not supported yet: the seal's
  DNS control would fail on every pod, so every run would fail.
- **Public egress on 80 and 443** from the run namespace for the proxy pod, and a way to reach the run worker's pod
  IP on its canary port (`runWorker.sealCanaryPort`, 34084) from the run namespace when no policy forbids it. A
  self-hosted forge on a private address needs `runWorker.runs.egress.extraCidrs`; the run worker refuses to start
  on `/0`, a block holding a whole private range or a supernet of one, a link-local or loopback block, an IPv6 block
  or a malformed one.
  A build store that is not on a public address on port 443 or 80 needs `runWorker.runs.egress.store` ("Build storage" below).
  An internal package registry that an agent may use needs `runWorker.runs.egress.agentCidrs`, by the same rule. It opens for
  the agent of every repository whose "What it may open" is a list; that list must name the registry's host too.
  These CIDRs are for addresses outside the cluster: Cilium, for one, never matches a pod of the same cluster by
  CIDR, so a forge that runs inside the cluster is not reachable this way there.

- **A network plugin that governs a pod's traffic to its own node's kubelet** (port 10250), or the node canary
  switched off. Each pod's seal tries its own node's kubelet and passes only when the connect is blocked. Measured
  2026-11-30 under `default-deny`: k3s with kube-router refuses at once and DOKS with Cilium drops it, so both keep
  the default (`runWorker.sealNodeCanary: kubelet`). A plugin that always lets a pod reach its own node fails every
  run; see the table below.

**The run worker's settings for the Kubernetes arm** (chart values; the variable is what the pod gets):

| Value | Variable | Default | Meaning |
|---|---|---|---|
| `runWorker.sealNodeCanary` | `SPIRE_RUN_K8S_SEAL_NODE_CANARY` | `kubelet` | `kubelet` or `none`. Anything else fails the render. |
| `runWorker.buildLane` | `SPIRE_RUN_BUILD_LANE` | `"on"` | `"on"` or `"off"`, quoted; see the table above. Anything else fails the render. |
| `runWorker.hostId` | `SPIRE_RUN_HOST_ID` | `""` | what the rows of the builds call this run namespace; empty is its name. See "The name of the host" |
| not a chart value | `SPIRE_RUN_CREDENTIAL_PROXY_MODE` | `ALL` | set by the chart: this arm runs no agent that holds a model credential. The render fails if `runWorker.extraEnv` names it. |
| `runWorker.startupSeconds` | (the startup probe) | 480 | must be at least 120 + `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` + `SPIRE_RUN_K8S_SEAL_DEADLINE` |
| `runWorker.replicas` | (the Deployment) | 1 | how many run workers; a whole number from 1 to 12, or the render fails. Not set: 1. Raise the quota with it. See "Several run workers" |
| `runWorker.reviewConcurrency` | `SPIRE_RUN_REVIEW_CONCURRENCY` | 2 | reviews at once; a whole number of at least 1, or the render fails. Not set (`helm upgrade --reuse-values`): 2 |
| `runWorker.buildConcurrency` | `SPIRE_RUN_BUILD_CONCURRENCY` | 1 | factory runs at once; the same rule. Not set: 1. See "Several builds at a time" |
| `runWorker.drainSeconds` | `SPIRE_RUN_DRAIN_SECONDS` | 6000 | how long a replaced run worker may finish its work; a whole number, 0 for no drain, or the render fails. Not set: 0. The worker refuses to start when it is above 0 and shorter than its longest run. See "A deploy waits for running work" |
| not a chart value | `SPIRE_RUN_TOPIC_PARTITIONS` | 12 | the partitions that the two topics of the runs get at least; set by the chart. See "Several builds at a time" |
| `runWorker.runs.quota.*` | | seven keys | see the quota above |
| `runWorker.runs.disk.size` | `SPIRE_RUN_K8S_DISK_SIZE` | `2Gi` | the claim of a run that pushes |
| `runWorker.runs.disk.storageClass` | `SPIRE_RUN_K8S_DISK_STORAGE_CLASS` | empty | empty: the cluster's default class |
| `runWorker.runs.egress.store` | `SPIRE_RUN_K8S_EGRESS_STORE_PORT` with `SPIRE_RUN_K8S_EGRESS_STORE_CIDR`, or with `SPIRE_RUN_K8S_EGRESS_STORE_NAMESPACE` and `SPIRE_RUN_K8S_EGRESS_STORE_POD_LABELS` (`key=value`, with commas between) | empty | the way to a build store that is not on a public address on port 443 or 80; see [Build storage](#build-storage). Set the variables yourself only for a run worker outside the cluster |
| `runWorker.extraEnv` | `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` | 600 s | how long the publisher pod may clone, check and push. Raising it needs a higher record age on `run-commands-in` and a higher `runWorker.drainSeconds`, each by twice as much; the worker refuses to start without it and names the setting |
| not a chart value | `SPIRE_RUN_K8S_SELF_CHECK` | `enforce` | `skip` turns the start-up check off, for a worker outside the cluster. The chart never sets it, and the render fails if `runWorker.extraEnv` names it (an `extraEnvFrom` Secret or ConfigMap cannot be read at render time; keep it out of those). Any other value refuses startup. |
| (the chart's pod labels) | `SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS` | the chart's labels | how the self-check's probe policy finds the run worker pod |
| `runWorker.extraEnv` | `SPIRE_RUN_K8S_UNIT_START_TIMEOUT`, `SPIRE_RUN_K8S_SEAL_DEADLINE` | 300 s, 60 s | raising either needs a matching `startupSeconds`, and a higher `drainSeconds`; `tests/render.sh` checks the rendered probe against the values set here (not against `extraEnvFrom`) |
| `runWorker.extraEnv` | `SPIRE_RUN_REVIEW_CLONE_DEPTH` | 100 | how deep a review run first clones the pull request and its target branch; init deepens it until the merge base is whole (docs/factory/RUN-TOPOLOGY.md §6B). `0` clones every branch whole, as builds do |

**The run worker refuses to start: reasons and fixes.** Before it takes a run, the run worker checks the cluster. A
refusal is one line in its log and the pod's last log, `The cluster self-check refused this cluster (<reason>:
<detail>): ...`; the log fields are `selfCheckReason` and `selfCheckDetail`. Read it with `kubectl -n <release
namespace> logs <run worker pod>`. A pod that restarts in a loop is this, not a crash.

| Reason | What it means | Fix |
|---|---|---|
| `kubernetes_too_old` | the API server is older than 1.29 | upgrade the cluster |
| `permission_missing` | the worker's service account lacks a verb of the chart's Role, or the run namespace does not exist (the access review fails first) | install the Role and RoleBinding in the run namespace (`runWorker.enabled`) |
| `permission_excess` | the account may also `get`, `list` or `watch` secrets, `create` pods/exec, pods/attach or pods/portforward, `patch` pods/ephemeralcontainers or `patch` networkpolicies (the reason names the verb) | remove the extra binding: a unit that escaped would inherit it |
| `run_namespace_missing` | the run namespace does not exist | `runWorker.runs.createNamespace: true`, or create it |
| `default_deny_missing` | no `default-deny` NetworkPolicy in the run namespace | the chart's run namespace policies |
| `egress_not_enforced` | a probe pod that a policy shut reached the worker | the network plugin does not enforce egress `NetworkPolicy`: use one that does |
| `canary_unreachable` | a probe that a policy lets through could not reach the worker's canary | check `runWorker.sealCanaryPort`, the worker labels and that a policy on the release namespace admits the run namespace on that port |
| `ingress_not_enforced` | a stranger pod reached a pod that only a peer may reach | the plugin does not enforce ingress policy: use one that does |
| `self_check_unfinished` | a probe pod did not finish (image pull, quota, scheduling) | read the detail; check that the publisher image is the new one (it holds `spire-listen`), the quota and the unit start timeout |
| `SPIRE_RUN_K8S_SELF_CHECK is ...` or `SPIRE_RUN_K8S_SEAL_NODE_CANARY is ...` | a value other than `enforce`/`skip`, `kubelet`/`none` | correct it |
| the pod is killed with no log line | the startup probe ran out | raise `runWorker.startupSeconds` |

**A seal failure naming `:10250` on every run** (`network_policy_not_enforced`, the open target ends `:10250`): first
read which pod's seal names it. The unit pod's policy blocks its node in every case, so a failure on both pods means
the network plugin always lets a pod reach its own node, and the node canary can never pass. If **only the proxy
pod's** seal (`unit-<id>-proxy`) names `:10250`, the likely cause is node addresses outside the private ranges, which
the proxy pod's egress policy allows: add the nodes' public blocks to `runWorker.runs.egress.deniedCidrs`, and do not
choose `none` for it. For the first case only, set
`runWorker.sealNodeCanary: none` (`SPIRE_RUN_K8S_SEAL_NODE_CANARY=none`). It has a cost: the proxy pod's seal then
depends on the run worker's listener again. Read docs/SECURITY.md, "The node canary", first. A seal failure naming
another target is a policy that does not hold; do not use `none` for it. Also unsupported: NodeLocal DNS cache
(a link-local DNS address) and an IPv6-only node address; both fail every run (docs/SECURITY.md).

**When a review run ends early.** The run's page shows the cause and the detail:

| You see | What happened | What to do |
|---|---|---|
| `IMAGE_UNAVAILABLE`, after about two minutes | a node could not pull an image of the unit | check the image name, the tag and the registry's access |
| `SANDBOX_LOST` with a reason such as `Evicted` | the cluster removed the pod (a drain, pressure on the node, a preemption) | nothing; automatic restart runs the review again. If it repeats, check the node's memory and disk. A unit that filled its own volume is not in this row: the detail says so, and no restart follows |
| `quota_exceeded` in the detail | the run namespace is full | raise `runWorker.runs.quota`, or lower `reviewConcurrency` or `buildConcurrency` |
| `WORKER_FAILED` with `worker_stopped` | the run worker stopped during the review (a restart, or a deploy that did not wait long enough) | nothing; automatic restart runs the review again |

A stop of the run worker ends its open reviews. On Kubernetes a deploy drains first, so its reviews end by themselves; what is left when that time is over is
ended too. The stop has 90 s for it (on Kubernetes `terminationGracePeriodSeconds` is the drain and these 90 s; Compose
sets `stop_grace_period: 90s`). The worker ends its reviews within `SPIRE_RUN_SHUTDOWN_BUDGET` (default `45s`), and then
interrupts its builds, which takes up to 7 s more. 30 s are kept for the close of its connections to the broker. Keep the budget below 52.5 s, or below 49.5 s on Kubernetes with a drain, or the worker refuses to start. Within the
budget it stops every open review's unit, sends every `worker_stopped` report, then waits for the broker with the time left. A review that is already finished reports its own result: the worker waits for that report
too, within the same budget. A report not taken by then is left to the next worker's watchdog.

**The run worker's liveness.** Every 30 s the worker writes the heartbeat of the leases it holds
(`SPIRE_RUN_LEASE_HEARTBEAT`), and another worker's watchdog reaps a lease older than 10 minutes
(`SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS`, 600) as abandoned, stopping its agent. A worker that is up but cannot write the
database would keep running units its sibling is reaping, and a run could get two results. So a worker whose heartbeat
has not been written for `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT` (default `5m`) is no longer live: `/q/health/live` is down
(the check `lease-heartbeat`, whose data names the age and the limit in seconds). A heartbeat with no lease to write
counts when the database ran it. The timings, all before the 10-minute horizon:

| Step | Time |
|---|---|
| Heartbeat | every 30 s |
| Liveness limit | 5 min since the last heartbeat written, or since start |
| Kubernetes: the probe fails 3 times, 15 s apart; no answer in 5 s is a failure | about 45 s later |
| The stop (`SPIRE_RUN_SHUTDOWN_BUDGET`) | 45 s, inside the 90 s stop grace |

On Kubernetes the liveness probe restarts the pod. When the heartbeat is the cause, the worker does not drain and has 90 s for the stop. Under Compose nothing probes, so the worker ends itself
(`SPIRE_RUN_HEARTBEAT_SELF_EXIT=exit`, the default): it logs one ERROR naming the age and the limit, stops through the
normal shutdown (the open reviews are ended within the budget) with exit code 3, and the service's
`restart: unless-stopped` starts it again. The chart sets `SPIRE_RUN_HEARTBEAT_SELF_EXIT=off`, because an exit of its own
would race the kubelet. A new process gets the whole limit again, so a worker whose database accepts connections but refuses
writes (read-only, say) restarts at most about once every 6 minutes. A database that cannot be reached at all
fails the start at once (Flyway migrates at start), so the restart rate is then Docker's restart delay or
Kubernetes' CrashLoopBackOff, not the limit. The worker refuses to start unless the limit + the time
to notice it + the shutdown budget + 90 s of stop grace is below the stale horizon (300 + 60 + 45 + 90 = 495 s by
default). The time to notice it is the larger of 60 s of probes and `SPIRE_RUN_LEASE_HEARTBEAT`, because under Compose
the self-exit looks once per heartbeat: with a 150 s heartbeat the longest limit is 600 − 150 − 45 − 90 − 1 = 314 s.

**Signing a Codex seat in on Kubernetes.** A harness review can be paid with a Codex seat (Settings → AI providers → Harnesses
→ sign in). Nothing new is installed: the run worker you deployed does it, with the same ServiceAccount and the same
Role. **The Role does not grow.** What you do and see:

1. Upgrade the orchestrator first, then the run worker. An old orchestrator cannot read the run worker's progress
   messages and dead-letters them. The run worker takes the new publisher image with it: the sign-in's courier is
   `spire-courier`, in the publisher image; an old image has none, and every sign-in then fails. One `helm upgrade`
   rolls both at once (they share `image.tag`), so hold the run worker back while the orchestrator rolls:

   ```bash
   kubectl -n <release-namespace> rollout pause deployment/spire-run-worker
   helm upgrade <release> <chart> -n <release-namespace> -f <your-values>   # no --wait
   kubectl -n <release-namespace> rollout status deployment/spire-orchestrator
   kubectl -n <release-namespace> rollout resume deployment/spire-run-worker
   ```

   A paused Deployment takes the new spec but starts no new pod until it is resumed. Do not pass `--wait` to this
   upgrade; wait on the orchestrator with `rollout status` instead.
2. Start the sign-in in the dashboard. The run worker makes one pod, `signin-<digest>`, in the run namespace, with a
   policy of the same name. The pod's seal runs first, then the vendor's sign-in command. The dashboard lists the steps:
   unit created, placed on a node, checking the network lock, network lock holds, starting the sign-in tool (the node may
   be downloading its image), waiting for the code, waiting for you to approve, saving the seat.
3. The dashboard shows the vendor's link and a code. Open the link, enter the code and approve. The worker takes the
   result when the command ends; the pod and its policy are then removed. `kubectl -n <runs> get pods` shows a
   `signin-*` pod only while a sign-in runs.

**If a sign-in fails**, the dashboard names the reason. Start it again after you act:

| Reason | Meaning | What to do |
|---|---|---|
| `image_unavailable` | The node could not pull the agent image. | Check the agent image name and the registry; pull it on the node. |
| `policy_not_enforced` | The network lock did not hold, so nothing started. | The cluster must enforce NetworkPolicy; see the self-check above. |
| `start_window_spent` | The tool did not start in time (a slow image pull). | Pull the agent image on the node first, then start again. |
| `sign_in_unit_failed` | The pod or the tool failed after the pod was made. | Read the run worker log for the `reason` field. |
| `sign_in_not_started` | No run worker showed a code in six minutes. | Check the run worker runs and has the agent image. |
| `worker_lost` | The run worker sent no sign of life for 90 seconds. | Check the run worker. The row ends 90 to 120 seconds after the last sign; the pod goes when a worker reads the cancel. |
| `worker_stopped` | The run worker stopped (a restart, or a deploy that did not wait). | Start the sign-in again. |

**A deploy waits for an open sign-in,** as it does for a run ("A deploy waits for running work"). With `runWorker.drainSeconds: 0`, and at a
restart, the old pod ends each open sign-in as `worker_stopped`: the key is in its memory and is lost. Then roll the run worker when no
sign-in is open.

The sign-in pod reaches **DNS and TCP 443 to public addresses, and nothing else**: not port 80, not a private range,
nothing in the cluster. The result leaves the pod only as ciphertext in the node's log; the key is in the run worker's
memory, so a run worker that restarts during a sign-in loses it, and you start the sign-in again.

**The first try on a fresh node may time out; try again.** The pod's image is the harness's agent image. A node that has
not pulled it must pull it before the sign-in command starts, and the dashboard waits four minutes for the prompt. A
second try finds the image on the node. To avoid the failure, pull the agent image on the node first. The dashboard now
names the failure (`start_window_spent` or `image_unavailable`). The progress and recovery are proven in CI, not live
yet (docs/UNVERIFIED.md, "Seat sign-in on Kubernetes, slice 5").

`helm uninstall` **deletes the run namespace** when the chart made it, and with it every unit still running. Wait
until `kubectl -n <runs> get pods` is empty first. A
namespace you made yourself (`createNamespace: false`) is not deleted, but the chart's objects in it are.

The docker compose install is unchanged: `SPIRE_RUN_RUNTIME` must now be set, and the compose files set `docker`
(docs/HISTORY.md, "Upgrading").

## The model catalog

The orchestrator prices models from a public catalog file, `ai-catalog/v1/catalog.yaml`
([its README](../ai-catalog/README.md)), read every 6 hours from this repository's `master` with no setup.
Two optional variables change that, in `deploy/.env` for Compose or `orchestrator.extraEnv` for Helm:

| Variable | Default | Meaning |
|---|---|---|
| `SPIRE_LLM_CATALOG_URL` | the file on `master` through raw.githubusercontent.com | Another https copy (a fork, a tag, an internal server), or `none` to use only the copy built into the image. |
| `SPIRE_LLM_CATALOG_REFRESH_INTERVAL` | `6h` | How often the URL is read; `off` reads it once at startup. |

A file that fails validation, or a URL that does not answer, never replaces the catalog in use; Settings → AI providers →
Models shows the last error and the attention row `LLM_CATALOG_STALE` appears after three missed intervals. A
manual model in Settings with the same name as a catalog model wins on that install. Claude Code offers every
enabled Anthropic model the catalog and the manual models hold; its image carries no model list.

## API keys and budgets

Settings → AI providers holds every vendor key. One key can pay for reviews and for agent runs, so you enter it once.

- A provider is a name, a vendor type and a base URL. It has one or more keys, and the app uses them in turn.
- An agent run uses only keys of a provider at the vendor's own address. A key for a compatible gateway pays for
  reviews on the API only.
- A key can have a monthly budget in USD and a reset day. When this app has spent the budget, it stops using the key
  until the reset day (midnight UTC) or until you raise the budget. The last call or run can go over it. The app does not
  see what the same key spends elsewhere, so set a limit at the vendor too.
- Enter one key once. If two providers hold the same key, which an upgrade can cause, the budget counts each copy alone:
  split it, or remove one copy. The orchestrator's log names such keys at the upgrade.
- To replace a key, edit it and enter the new one. The app tests it before it saves it.

An upgrade to the release that adds this moves your keys and cannot be undone without a backup. Do the steps in
docs/HISTORY.md, "Upgrading (one pool of provider keys)", first.

## Build storage

Settings → General → **Build storage** says where a finished build is to be kept while it waits. **Disk** is the default and
needs nothing. **S3** is any S3-compatible bucket: a cloud store, or one of your own such as Garage or SeaweedFS.

With S3 selected, a run worker sends each finished build to the bucket, encrypted. When the bucket is known to have the whole build, the
disk of the build is deleted (on Docker its containers, volumes and networks), and checks, later steps and deliveries read the bucket. When the upload fails, the build stays on its disk,
goes on from there, and the run page says why. The time of an upload does not count against the time limit of the ticket. The build holds its slot
during an upload. In the live test on Kubernetes, a store that gave no answer added about 4.5 minutes, and a slow upload ran for about nine minutes. The longest time
comes from `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` (600 s, set in `runWorker.extraEnv`).

- **The bucket then has the only copy.** Do not delete the bucket or its objects while builds wait, and set no rule that deletes objects by age.
  A bucket that is gone answers as a build that is gone: the build is lost and must be made again.
- **When the store is down,** a delivery waits and goes on when the store answers; the page of the item says so. A check says that it could not run, and can be
  repeated. **Retry build** is refused, says that the store gives no answer, and the decision stays open; press it again later. The next plan
  step, and a retry that already waits for a slot, are sent when the store answers. One answer of the store counts for a minute.
  An `/approve` comment on the ticket is not taken then, and a reply on the ticket says so: write a new comment when the store answers. `/reject` works as always.
- **An item waits, and the store answers.** The publisher has about 4 minutes on Docker and 2 on Kubernetes to download and open the build. A build that needs longer, or an object that is damaged,
  is tried again each minute and is not delivered. The log of the run worker names the cause. On Docker, `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS=540` on the orchestrator gives the longest time, 8 minutes; a push may then
  also land that long after a stop. If that is not enough, stop the item and build it again with **Disk** selected.
- **A store that goes silent just after a build was sent** still ends that build. A later plan step then opens the verify gate again. A retry
  of the first build, or of an item without plan steps, fails the item; Readmit builds again from the base.
- **Keep the quota.** A waiting build needs no claim, but each build slot still needs two while it works, or four with a drain (`runWorker.drainSeconds` above 0). This is for one run worker. With more, count the four once for each of them, also without a drain ("Several run workers"). Leave room for builds whose
  upload failed.
- **A store with `http://` keeps each disk longer.** The disk goes only after the link of the upload has ended, 45 minutes or more after the
  build was stored, and after the run worker has read and opened the whole object. Until then the build counts in the quota. With `https://` the disk goes at once.
- **A run worker on Kubernetes that this chart did not install** needs `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS=300` on the orchestrator. Its own
  default is 30, which is too short for a pod that starts and reads the store.

A place that you no longer use stays in the card with its keys, because a build may be in it. You can delete it when no open
work item has a build there. The run worker needs the keys to delete the objects of ended work items, and it only starts
with that after `SPIRE_RUN_HELD_RETENTION` (7 days by default). With `0` it never does. A store that gives no answer delays it more. So
look into the bucket before you delete the place: what is there at that moment stays there.

1. Make a bucket that nothing else writes to. The app does not make it.
2. Make a key that may do only what is needed:

   | Right | On | Why |
   |---|---|---|
   | write, read and delete objects | the path in the bucket | to keep a build and remove it later |
   | list | the bucket | without it the store answers "access denied" for a missing object, and the app cannot tell a lost build from a refused key |

   As an AWS policy, for the bucket `my-builds` and the path `builds`:

   ```json
   {
     "Version": "2012-10-17",
     "Statement": [
       {
         "Effect": "Allow",
         "Action": ["s3:PutObject", "s3:GetObject", "s3:DeleteObject"],
         "Resource": "arn:aws:s3:::my-builds/builds/*"
       },
       {
         "Effect": "Allow",
         "Action": "s3:ListBucket",
         "Resource": "arn:aws:s3:::my-builds"
       }
     ]
   }
   ```

   With an empty path the first resource is `arn:aws:s3:::my-builds/*`. Whether a list right that is limited to the path is
   enough depends on the store. **Test** shows it.
3. Enter the address without the bucket, the region, the bucket, the path and both keys. For AWS the address is
   `https://s3.<region>.amazonaws.com`, with "Path-style address" off. Most other stores want it on.
4. Press **Test**. It writes, reads and deletes one small file, and asks for one that does not exist. Then save.

**On Docker, look at the way to the store too.** The containers that write and read the bucket are on Docker's default bridge. The store must answer
there, and not only on the host or in the network of a Compose project.

- **Behind a company proxy,** a store with `http://` needs a direct way from the default bridge: an upload, a check and a delivery never use the proxy for it. Only the clone of a build that starts from a stored one goes through the
  proxy, as a tunnel. When the proxy refuses that tunnel, name the store in `SPIRE_RUN_NO_PROXY`.
- **With two Docker hosts the store must answer from both.** Each one can then check and deliver the stored builds of the other one. A build that is only on a disk stays with its host ("A second Docker host", above).
- **What is left of a stopped item.** With Disk, the workspace volume of its build can be read on the host until the retention ends. With S3 the same is
  true for a build whose disk was not deleted before the stop, for example in the 45 minutes after an `http://` upload. After the disk is deleted only the encrypted file is left.
- **Test does not prove this way.** Look at "Kept in when finished" on the page of the next finished build.

**On Kubernetes, look at the way to the store too.** The pods of a run may open public addresses on port 443 and 80. A store on another
address or port needs one value of the chart. Give one of the two shapes:

```yaml
runWorker:
  runs:
    egress:
      store: {cidr: 192.0.2.10/32, port: 9000}                                 # outside the cluster
      # store: {namespace: test-store, podLabels: {app: test-store}, port: 9000} # in this cluster
```

- For a store in the cluster use the second shape, because some network plugins never match a pod of the same cluster by an address.
  `port` is then the port of the pod and not of the Service.
- The chart refuses a block that holds a whole private range, and one that is loopback or link-local. A label needs a value. The setting
  holds no key.
- The rule is for the pods that run trusted code only. An agent and its checks do not get it.
- When you correct the rule, a delivery that waits for the store gets the new one at a next try: the run worker deletes the old network policy and makes
  it again. Some network plugins hold an old policy with a finalizer. When it is not gone within 20 seconds, or the API server did not make the policy in time, nothing is published, the delivery waits and is tried
  again each minute, and the page of the item and the bell say that the publisher could not be made ready. The log of the run worker then names the policy or the answer of the API server. When it names the policy, look for a finalizer on it.
  Other items do not wait for this. A build that is still on its disk
  keeps the old policy, because it does not need the store, and waits 5 seconds at most. Upgrade while no delivery is running: a restart of the run
  worker during one can stop that item with `publication_permit_expired`.
- **Test does not prove this.** It runs in the orchestrator, and that pod has another network. Look at "Kept in when finished" on the page of the
  next finished build: it says S3, or why not.

- The keys are entered here only. No environment variable or Secret sets them. They are stored encrypted with
  `SPIRE_ENCRYPTION_KEYSET`.
- `http://` works only for a private address. A build that starts from another one needs an IPv4 address of the store. A disk is freed only when the
  store has one, on Kubernetes and on Docker, so a store with `http://` and IPv6 only keeps every disk. Leave room in the quota, or use `https://`. The builds are encrypted before they leave the pod, so nobody on the network can read
  them. The rest of each request is not hidden: the address, the size, the access key without its secret, and the signed link. Who sees a
  link can use it while it is valid, to download that one encrypted object or to replace it. An object that was replaced does not open with the
  key of the build, so the disk of the build stays until the link has ended and the object has opened. An upload that somebody started with the link just before
  its end, and that is still being sent 15 minutes later, can replace the object after that. Use `https://` if you can: it hides the link.
- The orchestrator calls the store directly. It uses no proxy, and it refuses loopback (`localhost`), link-local and unspecified
  addresses. With "Path-style address" off it calls `<bucket>.<address>`, so that name must lead to the store. A store in the same Compose project is reached by its service name.
- Another address, bucket or path is another place. The old one is kept with its keys, so do not delete the old bucket.
- Saved keys go on to another path of the same bucket. A path that was saved before uses its own keys again. The card shows
  the end of the access key that Test and Save would use. Another address, bucket or path-style choice needs both keys again.

## Verifying a deployment

```bash
set -a; . deploy/.env; set +a
export DEV_VIEWER_PASSWORD=... DEV_OPERATOR_PASSWORD=...
./deploy/e2e.sh http://localhost:34700 http://localhost:34767
```

The same checks run over `https` through a test TLS terminator (`deploy/compose.tls.yml`, Caddy with its own
test root; the nightly e2e job does both):

```bash
docker compose -f deploy/compose.ghcr.yml -f deploy/compose.tls.yml --env-file deploy/.env up -d
docker compose -f deploy/compose.ghcr.yml -f deploy/compose.tls.yml exec -T tls \
    cat /data/caddy/pki/authorities/local/root.crt > /tmp/spire-tls-root.crt
SPIRE_E2E_CA_FILE=/tmp/spire-tls-root.crt ./deploy/e2e.sh https://localhost:34743 http://localhost:34767
```

Twenty-eight checks covering what no local dev run can: SCM ingress not being swallowed by the SPA,
role enforcement through the proxy, a WebSocket upgrade traversing nginx, a token minted for one
service being refused by another, and the gateway's live database privileges.

## Images

`:edge` tracks `master`, and every master build also publishes `:sha-<short>` (both amd64 only). A `v*`
tag publishes every image below as `:<version>` (the tag without its `v`) and `:latest`, for amd64 and arm64,
cosign-signed by digest with an SBOM and provenance (`release.yml`). For anything you intend to keep, pin
`SPIRE_VERSION` to a release version, or to a `sha-<short>` between releases. Each image carries its
licence as an OCI label and as a file (LICENSING.md, "Published images").

To check a release image's signature (keyless, bound to the release workflow's identity). Use **cosign 3 or later**:
the release signs with cosign 3, which stores the signature as a new-format bundle, and cosign 2 answers "no
signatures found" for a correctly signed image. Measured on `v0.1.0` (2026-11-15): cosign 3.1.4 verifies
`spire-run-worker:0.1.0`, cosign 2.4.1 does not find the signature.

```bash
cosign verify ghcr.io/artyomsv/spire-run-worker:<version> \
  --certificate-identity-regexp '^https://github.com/artyomsv/code-spire/.github/workflows/release.yml@refs/tags/v' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

| Image | What it is | Licence | Visibility |
|---|---|---|---|
| `ghcr.io/artyomsv/spire-{gateway,orchestrator,review-worker,run-worker,ui}` | The services and the dashboard | FSL-1.1-ALv2 | public |
| `ghcr.io/artyomsv/spire-publisher` | Run unit: clones, gates and pushes | FSL-1.1-ALv2 | public |
| `ghcr.io/artyomsv/spire-model-proxy` | Run unit: holds the model credential | FSL-1.1-ALv2 | public |
| `ghcr.io/artyomsv/spire-egress-proxy` | Run unit: the agent's only way out | Apache-2.0 | public |
| `ghcr.io/artyomsv/spire-agent-codex` | Reference Codex agent, model catalogue baked in | Apache-2.0 (Codex CLI: Apache-2.0) | public |
| `ghcr.io/artyomsv/spire-agent-codex-java25` | The Codex agent with JDK 25, for Java builds and their checks | Apache-2.0 (Codex CLI: Apache-2.0; JDK: GPL-2.0 with the Classpath Exception) | public |
| `ghcr.io/artyomsv/spire-agent-claude-code` | Reference Claude Code agent, reviews only | Apache-2.0 recipe; the CLI is Anthropic's | public |

The Claude Code CLI is "All rights reserved", under Anthropic's Commercial Terms, which say nothing
about redistribution. The image is published publicly by operator decision (2026-11-15) and removed on
Anthropic's request. You can also build your own with `./deploy/agent/build-claude-code.sh` and push it
to a registry only you can read; set `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE` to it and the three
`SPIRE_RUN_REGISTRY_*` values so the run worker can pull it (`deploy/.env.example`).

### Upgrading the run unit's images

`compose.ghcr.yml` names the unit images at `SPIRE_VERSION`, the run worker's own tag. **The run
worker pulls a unit image only when its Docker daemon does not hold it**, so a moving tag is pulled
once and never refreshed: after an upgrade on `edge`, units keep running the first `edge` that daemon
ever pulled, beside a newer run worker. Either pin `SPIRE_VERSION` to a release version or a `sha-<short>`
tag (a new tag is a new image, so it is pulled), or, on `edge`, pull the unit images on the run worker's
daemon at every upgrade:

```bash
for image in spire-publisher spire-model-proxy spire-egress-proxy spire-agent-codex spire-agent-codex-java25; do
  docker pull "ghcr.io/artyomsv/$image:edge"
done
```

### Operator steps after merge

docker.yml pushes the factory images for the first time on the first master build after the PR that
added them. No manual visibility step remains: each of the seven images (`spire-run-worker`,
`spire-publisher`, `spire-model-proxy`, `spire-egress-proxy`, `spire-agent-codex`, `spire-agent-codex-java25`,
`spire-agent-claude-code`) carries the `org.opencontainers.image.source` label, so GHCR links it to this
public repository, the workflow's token may create it, and it is created **public**. Once the build is green,
pull each anonymously to check.

`spire-agent-claude-code` is public by operator decision (2026-11-15). If Anthropic asks for its removal,
delete the package in GHCR and drop it from the `agents` matrix in `docker.yml`.

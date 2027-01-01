# Decisions

Architecture decision records for Code Spire. Newest first.

---

## ADR-053 — A store for finished builds is set in the app, and disk stays the default

**Status:** the setting (artyomsv/code-spire#673) and the messages, tables and commands (artyomsv/code-spire#674) are built (2026-12-23)
and tested in CI. The settings card also passed a check on a local stack over plain HTTP. On Kubernetes a finished build is put in
the bucket (artyomsv/code-spire#682, tested in CI on kind) and read from there, and its disk is freed (artyomsv/code-spire#683).
Docker does the same since artyomsv/code-spire#675. Both live-proven 2026-12-24 with a local MinIO (docs/factory/S3-STORAGE-ACCEPTANCE.md).

**Context.** A finished build waits on disk for its decision: a claim on Kubernetes, a volume on Docker. With several builds at a
time these disks fill the quota, and a claim ties a build to the node or the zone of its disk. An S3-compatible bucket has
neither limit. Many installations have no such store, so it cannot be required.

**Decision.**
- **Disk is the default, and the store is a choice.** An admin chooses it in Settings → General, "Build storage".
- **The keys come from the form only,** and are stored encrypted. There is no environment variable, ConfigMap or Secret for
  them and no fallback, so there is one place to look and one place to change them.
- **A place is an address, a bucket and a path.** Each has a row in `build_store`. Choosing another place retires the row before
  and keeps its keys, because builds may still be there. Choosing the first place again uses its first row.
- **A saved key stays with its address, bucket and path style.** These decide the host that is called: with the path style off
  that is `<bucket>.<address>`. For another one both keys must be typed. A place that was saved before uses its own keys, and
  a new path in the selected bucket takes the keys of the selected place. An admin who cannot read a key
  must not be able to send it to a server of their own.
- **The address is checked at the connect, in the client's name lookup,** not only when it is typed. Both look at the host
  that is really called. Loopback, link-local and
  unspecified addresses are refused there. Private ones are allowed: that is where a store of your own is.
- **Each key is encrypted for its own column and its own place:** address, bucket, path and path style. A person who can write
  to the table but has no keyset can neither read a key nor change where it is used. The region is left out, because it does
  not change where a request goes. Only `BuildStoreCipher` opens the keys, also for artyomsv/code-spire#674 and later tasks.
- **Failures have names.** The client gives one cause of a fixed list and never the text or the address of a call.
- **Test asks for an object that does not exist.** A key that may not list the bucket gets "access denied" for it, and then a
  lost build and a refused key look the same. So such a key does not pass.
- **A module of its own, `spire-object-store`,** on the AWS SDK for Java 2 with its Apache client. No type of the SDK is in its
  public surface. It is not the `BlobStore` port, which holds review context in Postgres.

**Amended 2026-12-23 (artyomsv/code-spire#674, step 1: messages, tables, the object and the commands; built, tested in CI, no build
is moved yet).**
- **One object for each build: one bundle, encrypted.** A test proves that one bundle is enough for a check, for the
  next step after several steps, and for a publication. So nothing else of the disk has to be kept. The gate, which has a clone
  from the forge, proves for each build which bundle that is; without a proof the build stays on its disk.
- **The object is named in the row before it can exist.** The claim of a build writes the store, the name and the data key. A
  crash after the upload therefore leaves a debt that a sweep pays, and never an object that nobody knows.
- **The disk is the copy until the store confirmed the object.** A failed upload keeps the disk and the build goes on.
- **Only "404" means that a build is lost.** Every other answer, and none, releases nothing. Three names say where it was
  noticed. `RUNTIME_UNAVAILABLE`: the run worker asked before a step or a retried build and started no container. `STORE_UNAVAILABLE`: a
  container of the publisher could not read the object. `RunWorkStoreUnavailable`: the run worker did not take a publication
  permit, and the delivery waits.
- **A delivery waits for a silent store when only the store has the build.** The run worker knows where the build is. On an arm
  that frees disks, and when the disk does not have the build, it asks the store before it claims a permit. Without an answer it claims
  nothing and gives the permit back. After that the
  orchestrator asks the store before it sends another permit, at most once a minute for each store. Neither cancels the run. The bell names
  the store.
- **The keys travel two ways.** Each command brings the stores it needs. `cs.build-stores` brings all of them after a change and
  every ten minutes, because the sweep needs the keys of a store for which no command comes any more.
- **Only an admin deletes a store,** and not while an open work item needs it. A list that does not name a store removes
  nothing: only its id among the deleted ones does. The keys are in the setting and in the run worker's copy, and in no other row, so a delete removes them. Time alone deletes nothing, because a ready build waits with no limit.

**Amended 2026-12-23 (artyomsv/code-spire#682, step 2: the write side on Kubernetes; live-proven 2026-12-24).**
- **The gate of a held build sends it.** It has the clone that proves the bundle, it runs after the agent has ended, and it is the
  last pod of the build. It prints its checkpoint first, then uploads, and ends with the exit code that the check gave. So an
  upload that fails, hangs or runs out of time changes nothing about the build: it is ready on its disk, and says why.
- **A gate whose answer is lost is run once more.** Its pod can be evicted, its log cut or begun anew, or its time over during the
  upload, while the build is whole on its disk. A gate changes nothing: it reads the disk, clones from the forge and pushes nothing. So the arm removes the first
  gate, waits until it is gone and makes a second one without a link and without a key. That one decides. The copy counts as not
  confirmed, and nobody asks the store about it. There is no third gate, and none for a build that was stopped meanwhile. When the first pod cannot be removed, for
  example on a lost node, the build fails as before. **Never a second publisher that pushes:** the first may have pushed.
  Rejected: a copy of the log while the gate still works, and lines that are repeated after the upload. Both only make the time shorter in
  which an answer can be lost. The price is time: the record of a build may wait for two gates, so its limit is 105 minutes and not 90.
- **The time of the upload is not the build's.** The active time of a build ends before its gate starts, so a slow store takes nothing
  from the time limit of the ticket.
- **The link and the data key exist only in the Secret of that one pod,** which is made with the pod and deleted after it. They are
  not in the stored unit, and the arm refuses them for a publisher that pushes. The link lives as long as the pod may.
- **The gate gets what is left of its time, less one minute.** It gets it as a number of seconds and as a moment, and the earlier one
  counts, so a pod that starts late does not work past the end. With nothing left it uploads nothing and says `no_time`.
- **The word of the gate is not enough.** The run worker asks the store for the size of the object. The same size writes `stored_at`,
  and only then the build is ready in the store. Another size, no object or no answer leaves it on the disk.
- **The disk stays, and everything reads it.** Nothing frees it in this step (`PublicationRuntime.dropsKeptWork`).
  - A check, a later step and a retry use the disk only. Whether one can start from a build is decided by the disk alone: nothing can read
    the object yet, so an object without its disk helps nobody. A plan step then fails `CHECKPOINT_MISSING`, and a retry starts from the base.
  - No delivery waits for a store in this step. The orchestrator sends the permit without a question, and the run worker publishes from the
    disk without one. A build whose disk is lost is lost, whatever the store says, until something reads the object.

**Amended 2026-12-24 (artyomsv/code-spire#683, step 3: the read side on Kubernetes; live-proven the same day).** This replaces "The disk stays, and
everything reads it" above.
- **The store first, then the disk, then the store again.** Each reader asks in this order: the store when it says that it has the
  build; else the disk when it can be read; else the store, whose container then says whether the build is gone (404) or the store is
  only silent. A build that no store confirmed is read from the disk only. The disk is not first, because a claim that is bound to a
  dead node looks whole and its pod would never be placed. "Has the build" means the size that was confirmed: a cut object is never taken before a
  good disk. With an `http` store the disk is first, because until the disk goes somebody may have replaced the object.
- **The disk goes when the ready is stored.** The run worker sends the ready first, because a removal may take minutes. Then it asks the store for the size once more. Only the same size
  as before frees the disk. No answer, another size or a refused delete keeps it, and a sweep tries again. By then the gate has ended for
  good, a second one included, so no gate can need the claim. The drop takes the lock of the build and is refused while anything uses it.
- **With an `http` store the size is not enough.** Somebody on the network path can read the PUT link and replace the object with one of the same size. So
  the disk goes only when both hold: the link has ended, with 15 minutes for clocks that differ, and after that the worker has read the whole object
  and opened it with the key of the build. The cipher authenticates, so what opens is what was sent. The price is a disk that stays 45 minutes
  or more. The disk also stays when the store has no address that a clone could use: over `http` that is an IPv4 address, and the other readers need none. What is left: a store checks the link when an upload starts, so an upload that began in time and is still being sent after the 15 minutes can replace the only copy.
  Only `https` closes that. Rejected: a digest beside the size (while the link lives, somebody can replace the object after it was checked), `If-None-Match` (not every store obeys it) and the ETag (it is not the same thing at every store).
- **A link is made for one container, just before it starts.** The saved unit has none. It is not in a command, in a row or in a log.
- **A clone reads through its fetch proxy.** Pod U can open nothing else and can look up no name. So for an `http` link the run worker looks the store up,
  checks the address and gives it to the clone. That link goes through the proxy as a tunnel (`CONNECT`) to this address only: a plain request would
  write the signed link to the log of the proxy. The tunnel hides nothing from the proxy itself or from the network. An `https` link is asked for by its host
  name: the proxy looks the name up, and the certificate proves the store.
- **A publisher that could not read the store gives its permit back.** It says `STORE_UNAVAILABLE` before any push
  and exits with 1. (Exit code 3 with `CHECKPOINT_MISSING` is a 404: the build is lost.) The worker decides by the cause. The order is:
  first the row goes from `publishing` to `ready` and the report is owed, in one transaction; then the worker lets go of the build and sends the report; then the
  arm forgets the permit and removes its pod, under the lock of the build. The report does not wait for the removal: the orchestrator takes it only while the
  permit lives. A next permit that comes during the removal waits up to 30 s for the lock, and is then not taken and asked for again. When the arm could not
  forget the permit, or the worker died before that, the next permit does it before it is claimed. A pushed build is reported before its unit is removed, for the same reason. The row proves that this is safe: only a give-back leaves a build `ready` with a permit on it, and the row forgets that permit when the arm has cleared it. A publisher
  whose end nobody could read may have pushed. Its permit is never given back, and it is never made twice.
- **A corrected store rule replaces the policy of the publisher** (added with artyomsv/code-spire#676). On a next try, a publisher that reads the store compares the network policy that is
  there with the rule of its run worker. An equal one stays. A different one is deleted and made again, before the permit is marked. When the old one does not go within
  20 seconds, or the API server did not make the policy in time, no publisher is started and the permit is given back with the cause `publisher_not_ready`: the store does not count as silent for other items, and the item and the bell do not blame it.
  A publisher that reads the disk keeps a policy that is there, and its whole step ends after 5 seconds, because its permit may live for 30. The delete names the version that was compared, so a repeated one cannot remove a policy that was corrected meanwhile. Rejected: to go on with the old policy (it can go during the push, and then the end is not known),
  a patch (the Role of the chart gets no new right), and to let the permit end (the item would stop). Live-proven 2026-12-25 on kind for a publisher that reads the store; the 5 seconds for the disk and an API server that fails were not run live.
- **A build that needs a silent store is not sent.** The orchestrator asks the store before it takes Retry build and before it sends a build that starts from a stored one. No answer
  leaves the gate open or the build waiting. Only a run worker knows whether the disk is still there too, so a retry can wait although it could have been read from
  the disk. Rejected: to open the gate again when the run has failed, which needs more state.
- **A link that cannot be signed ends nothing.** An earlier call may have started a publisher that pushed. So the worker looks for that
  one without permission to start another.
- Rejected: a claim that is filled from the store before each reader. It needs the disk space that this change frees, and one more pod.

**Amended 2026-12-24 (artyomsv/code-spire#675, step 4: Docker; live-proven the same day).** The rules above hold for Docker too. These points are different:
- **The upload has a container of its own.** On Docker the gate runs beside the agent, so it may not get a link. After the agent and the gate have ended,
  a container with `spire-handoff-store` mounts the handoff read-only and sends the one file that the gate proved. It gets the link and the data key, and
  nothing of the first publisher's environment, which holds the forge credential. The worker removes it when it has ended, also after a failure. A daemon can refuse that: then the worker logs it, and
  the container stays with its link and its data key until the next removal of the build. It carries the label of the hold, because one
  object of a run without it would block each later publication and removal.
- **Nothing of the build stays.** The drop removes the containers, the volumes and the networks. Kubernetes keeps an anchor with the permit on it; Docker has
  nothing like it. So a build that a store has needs no unit here: a check, a later step and a permit start without one.
- **"Is the disk there" is two questions.** A build can start from this one when the handoff volume is there. A check and a publisher also need the ended agent
  and the first publisher. The drop removes containers first, so a build that is half removed goes to the store. A daemon that gives no answer never means "gone".
- **The place of a publication is written down and never chosen again.** The run worker writes `publish_from` before it makes the publisher. Without it a
  worker that starts again could take the other place, and the publisher of the first one may have pushed.
- **The start of each publisher on Docker is written down too,** also of one that reads the disk, with S3 or Disk selected: an ended container can be pruned while the volume stays.
  The mark (`publisher_started_at`) is written after the container was made and just before
  it is started. A container that was only made has done nothing, so a failed create costs nothing. From the mark on the publisher may have pushed, and is only read. When it
  is gone, for example after `docker container prune`, the delivery ends as `PUBLICATION_UNKNOWN`. Nothing is published a second time.
  A publication that a worker without these columns had claimed counts as marked, because nobody knows. No mark means that nothing was started: when the disk and the publisher
  are gone then, the permit goes back. The give-back asks for the missing mark in the same statement, because a start may come meanwhile.
- **Only the arm that holds a build reads it, a clone too.** The store would give the build to every worker, but the arm that holds it also ends it. On another arm
  its checkpoint cannot be read, as with Disk: a step fails `CHECKPOINT_MISSING` and a retry starts from the base. No link is signed there. Rejected: `RUNTIME_UNAVAILABLE`. It
  fails the whole item for the retry of a first build, and a later step would ask for the same start for ever.
- **A disk goes only after the orchestrator has the ready of the build.** The row says so (`ready_sent_at`), and each removal asks it, on both arms. A ready that was not sent is sent again by each pass.
- **A permit that is given back:** the row first, then the container. The other order could leave a mark without a container, and that reads as "may have pushed".
  The ended container holds the forge credential, and no other permit may come. So each pass of the run worker also removes the ones that a dead worker or a refusal left.
- **An `http` store with IPv6 only keeps every disk here too.** A clone on Docker could look the name up itself, but it uses the address that the run worker gives it, as on
  Kubernetes. One rule for both arms can only keep a disk too long.
- **The permit of a stored build lives 300 seconds or more,** on both arms. The default of 30 is enough to push from a disk, not to download first. The orchestrator
  raises it for a build that it knows to be in a store. Rejected: a higher default for all, because the permit is also how long a push may still land after a stop.
- **The publisher on Docker reads for longer than on Kubernetes:** until 60 seconds before its permit ends, and 480 seconds at most. An upload may take 600 seconds, and two minutes
  for the download would leave some builds in the store for ever. The worker waits up to 600 seconds for a publisher that has started. The pull of its image
  comes before that and may take 600 seconds more, so the record of a permit may stay open for 28 minutes (`RunAckBudget`).

**Amended 2026-12-25 (artyomsv/code-spire#680, step 5: several Docker hosts; live-proven 2026-12-26 with two Docker hosts on one PC, docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md).** "Only the arm that holds a build reads it" stays. Inside one arm the host counts now.
- **The row names the host that made the build** (`work_run.held_on`), and only a run worker of that host removes its disk. With the arm alone, a worker on another host found nothing and recorded the build as removed.
- **A build without a host is nobody's.** An older run worker wrote no host. A worker names the builds that its runtime lists, and all others only while no other host of its arm has ever started (`runworker.run_host`). So one host needs no step, and with more a build can wait for a person. Rejected: the arm as proof. A host whose list failed would lose its builds to another one.
- **A Docker host reads a build of another one from the store only.** Disks are never copied between hosts. While the first host still has the disk, the store must say that it has the whole object. After the disk was dropped, any host may record the build as removed.
- **A command on a wrong host goes back** before the worker starts anything (`RunWorkHeldElsewhere`), and the orchestrator corrects the place and sends it again. Rejected: a topic for each host. A host that is gone would leave commands in it that nobody reads.
- **A host that is away: a wait with an end, and then a retry from the base.** The code of the base is in the forge, so any host can build again. Rejected: to wait for ever, and to call the build lost at once, because a restart takes minutes. A delivery waits without a limit: the build is paid for and approved.
- **A host that is gone for ever is for a person to say.** No code can tell it from one that is only off. The guide has the statements.
- **The second host is a run worker and no more.** It reaches the broker and the database of the first one over a private network. Rejected: ports with TLS and logins made by Code Spire. It ends no TLS anywhere (docs/TLS.md), and a VPN does it for both ports.

**Consequences.** The orchestrator grows by the AWS SDK, and since artyomsv/code-spire#674 the run worker too. A store that is reached only through a proxy cannot be used, because a
proxy looks names up itself and the check would see the proxy. A save does not need a passed test, so a wrong setting can be
saved; the form warns. MinIO is no longer named as the store to install, because its repository is archived.

---

## ADR-052 — The Kubernetes run unit is two pods

**Status:** slice 2 (hardening) is built on PR #462 and proven in CI only (see the 2026-11-30 amendment). Slice 1:
built on branch `feat/m5-k8s-review-runtime` (PR #461, 2026-11-29); proven in CI on kind with
and without an enforcing network plugin; live-proven 2026-11-29 on a local kind cluster with a host-run worker
([acceptance record](factory/M5-SLICE1-ACCEPTANCE.md)), not on the homelab or k3s, DOKS or `spired.dev`, nor through the
chart with an in-cluster worker. Design:
[the M5 design](superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md). Extends ADR-050 (reviews on a
harness) to a second runtime arm. The Docker arm is unchanged.

**Context.** Production (`spired.dev`) has no Docker daemon, so no harness review can run there. The Docker arm
keeps the agent off the egress proxy by putting them on different networks. A pod has one network namespace and a
`NetworkPolicy` selects pods, not containers, so one pod cannot keep that rule. A spike on 2026-11-28 also
measured that on kube-router (k3s) a new pod's network stays open for about one second after its first container
starts, though the policy existed first. DOKS with Cilium blocked from the first try.

**Decision.**
- **Two pods and an anchor.** Pod P holds the model proxy, the egress proxy and a fetch proxy. Pod U holds the init
  containers, the publisher (a native sidecar) and the agent. A ConfigMap, the anchor, is created first and owns
  every other object, so a crash between steps leaves something the watchdog can find and the garbage collector
  can delete. Per-unit policies pair the two pods by label; the chart ships `default-deny` (the `sign-in` policy waits for the sign-in runtime).
- **The seal.** The first init container of each pod proves the pod's network is closed to canaries (the run
  worker's own IP, and for U the API server) and open to its control, five rounds in a row. A pod that cannot show
  that never starts its agent. A cluster that does not enforce policy fails every run loudly and never runs open.
- **A fetch proxy that closes.** `fetch` clones through a tinyproxy in P that allows the forge host only, then
  connects to its close port; the proxy exits, and `fetch-closed` proves its port is dead before the agent
  starts. U's policy never changes. Two options were rejected. A policy swap (U starts open, the worker narrows
  it) puts the worker in every start, needs `patch` on policies and depends on how fast a change bites on each
  network plugin. Leaving the forge host allowed for the whole run would let the agent reach the egress proxy and
  push code to a forge of its choosing, which it cannot do on Docker.
- **Proxied review units only.** Every other unit is refused `kubernetes_reviews_only` before an object exists, so
  no deploy lets a build reach this arm. Builds and `PublicationRuntime` wait for a later milestone.
- **One Secret per container.** The arm never classifies an environment variable as secret; a container's whole
  environment is its own Secret, read with `envFrom`, so no pod spec holds a value. The operator accepted Secrets
  in etcd on 2026-11-28 (docs/SECURITY.md). Deterministic names let `cancel` and `destroy` delete them by name.
- **Client and layout.** fabric8's Kubernetes client, in its own module `spire-runtime-k8s`, which depends on the
  runtime SPI and never on a harness. The image's registry labels are read over HTTPS (`describeImage`), with no
  daemon and no pod.
- **A new harness stays free.** Nothing in the arm, the chart or the policies names a harness; everything comes
  from the SPI and the image contract.

**Not in slice 1** (slice 2 builds the first three; see the amendment below). The model and egress records
(`egressOf` and `modelProxyOf` return nothing yet), the node canary, the startup self-check with its canary pods, the
Kubernetes sign-in runtime for Codex seats, the deploy to `spired.dev`, a second cluster and the lane's `RECONCILE`,
`FOLLOWUP` and fork cases on this arm.

**Consequences.** A per-unit cost of two pods, seven Secrets (six environment Secrets and the inputs) and two policies. The seal adds about 4 s to a start.
Native sidecars need Kubernetes 1.29 or later. A node or host can reach a pod whatever a policy says, and the model
proxy trusts what reaches its port; both are recorded in docs/SECURITY.md. The Docker arm and the Kubernetes arm
now differ in places (no per-unit pid limit, volumes on node disk), listed in docs/factory/RUN-TOPOLOGY.md §6B.3.

**Amended 2026-11-30 (slice 2, PR #462, branch `feat/m5-slice2-hardening`).** Built and proven in CI on kind; the
slice's live proof (a scratch install on the homelab, then `spired.dev`) is not done. This closes the items that
"Not in slice 1" lists, except the sign-in runtime and the lane's other cases.
- **The node canary.** Each pod's seal also probes its own node's kubelet (`status.hostIP`, port 10250), which always
  listens. Two reasons. A `NetworkPolicy` does not reliably govern a pod's traffic to its own node, and nothing
  measured it per run. And pod P's seal had only the worker's listener as a canary: when that listener was absent,
  P read as sealed on a cluster that enforces nothing, with the vendor credential in it. The kubelet is a canary
  that is always there. The node IP is the seal's one environment entry, from `fieldRef`, with no value, so "no
  environment entry carries a value" still holds. `SPIRE_RUN_K8S_SEAL_NODE_CANARY` is `kubelet` (default) or `none`,
  for a network plugin that always lets a pod reach its own node; `none` logs a warning and gives up the proxy pod's
  protection (docs/SECURITY.md). Measured 2026-11-30 under default-deny on the homelab (k3s, kube-router: refused at
  once, after the known open first second) and on DOKS (Cilium: dropped); both keep `kubelet`.
- **Both pods prefer a node that is not the control plane.** A preference, weight 100, never a term that is required:
  a required term left every pod unschedulable on a one-node cluster (mutation-checked). The unit pod keeps its
  required affinity to its proxy pod. The spec's chart value for it is dropped. Amended 2026-12-15: the proxy pod
  also prefers (weight 100) a node with no other unit's proxy pod, so units spread; all 44 units of one evening had
  landed on one homelab worker.
- **The startup self-check.** The run worker checks its cluster once at start, before it takes a run
  (`SPIRE_RUN_K8S_SELF_CHECK`: `enforce`, the default, or `skip` for a worker outside the cluster; the chart never
  sets `skip`). In order: the server is 1.29 or later; one `SelfSubjectAccessReview` per verb of the chart Role passes,
  and get, list and watch on Secrets, create on pods/exec, pods/attach and pods/portforward, patch on
  pods/ephemeralcontainers and patch on NetworkPolicies are denied (too much is refused too); `default-deny` exists; then three
  probe pods that the arm creates and removes (policies select pod labels, never `ipBlock`): `peer`, which a policy
  shuts, must not reach the worker's canary (`egress_not_enforced`); `open`, which a policy lets through, must reach
  it (`canary_unreachable`: the canary is a true one); `stranger` must not reach a listener that only the peer may
  reach (`ingress_not_enforced`: the proxy pod relies on this). A refusal stops startup with one sentence per
  reason. The arm creates these policies itself, so CI on kind runs the objects production runs.
- **Records.** `egressOf` and `modelProxyOf` read the proxy pod's `egress-proxy` and `model-proxy` logs with the
  parsers that moved from the Docker arm to `spire-runtime`. A cancel deletes that pod before the worker reads, so
  a cancelled unit has no record here (Docker keeps them until destroy).
- **Model call paths come from the route.** `CredentialRoute.modelCallPaths` (exact paths, at least one) names the
  harness's model calls; the arm reports every 401 by route and the worker counts only those. No arm stores a
  harness's paths. A third-party route must declare them.
- **A quota.** The chart bounds the run namespace with a `ResourceQuota` (`pods` 10, `requests.cpu` 2,
  `requests.memory` 4Gi, `limits.cpu` 12, `limits.memory` 12Gi, sized for two review units and the self-check). It
  must grow with `reviewConcurrency`. *Since 2026-12-22 (artyomsv/code-spire#669)* the render compares the keys it can read (whole numbers, deploy/README.md) with the
  review slots, the build slots and one sign-in, and refuses a quota that is too small.
- **The worker's start takes longer,** so the chart's startup probe is `runWorker.startupSeconds` (480): a JVM start
  of 120 s, the unit start timeout (300 s) and the seal deadline (60 s). The HTTP port opens only after the
  self-check returns.

**Amended 2026-12-01 (slice 5, PR #467, branch `feat/m5-slice5-seat-signin`).** Built and proven in CI on kind; not
live-proven (the live proof is the plan's Task 6). This closes "the Kubernetes sign-in runtime for Codex seats" from
the list above, so a Codex seat can pay for a review on Kubernetes.
- **A sign-in is one pod.** `KubernetesSignInRuntime` (in `spire-runtime-k8s`) creates `signin-<digest>`: a seal
  (init), then `courier` (a native sidecar from the publisher image), then `signin`, the harness's sign-in command from
  `SignInUnitSpec` as its entrypoint with no environment. The result file sits on a memory-backed `emptyDir`
  mounted at its parent directory, writable in `signin`, read-only in `courier`. The pod has no `dev.codespire/unit`
  label, so no run unit's policy selects it. The pod's name is the claim: a name conflict from the API server is
  `AlreadyClaimed`, and the API server is the election, as the daemon is on Docker.
- **The courier prints ciphertext only.** `spire-courier` reads the result file once, seals it to a one-time public key
  and prints one line (`spire-sealed:v1:...`, or `spire-sealed:none` when there was no file). The envelope
  (`SealedEnvelope`, `spire-secrets`) is JDK crypto only: RSA-3072 OAEP (SHA-256 with MGF1 SHA-256) wraps a fresh
  AES-256-GCM key per seal. The node's log holds ciphertext, so "a credential is never printed" holds in substance. The
  publisher image gains `spire-courier`; it has no Tink and gets none.
- **The key lives in the run worker's memory.** One key pair per sign-in, in a map by unit id, never written anywhere.
  A worker restart loses it: the sign-in fails and the sweep says "start it again"; the credential is not exposed. A
  second run-worker replica could not read a result; the worker that started a sign-in must finish it.
- **The arm makes the policy.** The design's chart-wide `sign-in` policy is not built. The arm creates
  `signin-<digest>` after the pod, owned by the pod (its uid from the created pod), so the pod is the election and the
  policy goes with it. It allows DNS and TCP 443 to public addresses only (the private ranges and the configured denied
  CIDRs are excluded), no port 80 and no ingress. The Role does not grow: it already holds `networkpolicies` create and
  delete, `pods` create, get, list, watch and delete, and `pods/log` get.
- **`cancel` deletes, `result` waits.** `cancel` deletes the pod (5 s grace; 404 is success). `destroy` deletes the pod
  and the policy by name and answers true only when a read finds the pod gone. `result` waits up to 45 s for the courier
  to end, reads only the courier's log (anyone holding the public key could put a line in the `signin` container's
  output), refuses a restarted courier and accepts exactly one `spire-sealed` line.
- **Fail closed.** A seal that cannot prove the policy refuses the sign-in (`network_policy_not_enforced`); any failure
  after the create deletes the pod and the policy. The `signin` and `courier` containers both run as uid and gid 1001,
  so the courier can read a file the command wrote with mode 0600.
- **Why not copy or exec.** Kubernetes has no copy out of a stopped container and this design refuses `pods/exec`.
  Printing the file would leave a token in the node's log, so it leaves as ciphertext.

**Amended 2026-12-14 (slice 3, PR artyomsv/code-spire#546, lifecycle under load).** Tested in CI and
live-proven the same day on a local kind cluster (docs/factory/M5-SLICE3-ACCEPTANCE.md). A review that cannot run ends early, once, and with its real cause.
- **A missing image fails early.** A container that waits on an image problem for 120 s, or for the unit start timeout
  when that is shorter, fails the run `IMAGE_UNAVAILABLE`. The kubelet alternates between two reasons for one problem,
  so the time runs from the first of them. An invalid image name fails at once. A pull that succeeds late is no failure.
- **A disrupted pod is a lost sandbox.** An eviction, a drain or a preemption used to read as the agent's own exit. It is
  now `SANDBOX_LOST`, which automatic restart runs again. An agent that had already handed off keeps its result, and the
  pod's own deadline stays `AGENT_TIMEOUT`. A pod evicted for filling its own volume is no disruption: a new pod would
  fill it again, so the agent's exit stays the outcome and the detail names the volume.
- **A failed start leaves nothing.** The arm deletes the whole unit. When a delete is refused the anchor stays, so the
  watchdog can find the rest. The run's own failure is the one thrown.
- **A failed start is one result.** Once the failure is published, the worker takes the run's one reclamation claim.
  Before, the watchdog reported the leftover anchor as `SANDBOX_LOST`, a second result that may be charged. An
  unpublished failure is still the watchdog's to report.
- **The watchdog does not wait for an abandoned agent.** `RunRuntime.salvageAbandoned` stops a running agent and answers
  at once on Kubernetes. The default waits, so the Docker arm is unchanged.
- **A stopping worker answers for its reviews.** On `ShutdownEvent` it cancels each open review unit, then reports each
  run `WORKER_FAILED` with `worker_stopped`. It does not wait for a review to end: one may run for half an hour. The
  registry gives each run one answer, so a run that ends in the same moment has one result. Builds are left alone,
  because their checkpoint may be held. The chart gives the pod 60 s.
- **A full namespace is named.** A 403 from the quota reads `quota_exceeded`; the server's own text is not carried.

---

**Amended 2026-12-17 (the factory on Kubernetes, step 1, branch `feat/k8s-draft-runs`).** Live-proven the same day on a local kind
cluster ([record](factory/M5-K8S-DRAFTS-ACCEPTANCE.md)).
- **The arm runs proxied read-only units,** not reviews only. A specification or plan run clones, runs an agent and prints
  one artifact, as a review does, so it needs nothing new in the network. What makes a unit read-only is its publisher's
  command, `spire-publish-none`; a unit with inputs and a publisher that can push is refused.
- **The refusal is per kind of work** (`RunRuntime.refusalOf(LaneWork)`), `kubernetes_cannot_build` for a pushing run and a
  held build. It replaces `kubernetes_reviews_only`.
- **The chart proxies every unit** (`SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL`). The application default stayed `REVIEWS` until 2026-12-22 (ADR-050).
- **`SPIRE_RUN_BUILD_LANE=off`** is for a Kubernetes worker beside a Docker one. All run workers share one consumer group on
  `cs.run-commands`, so the Kubernetes worker took some builds and refused them, and its recovery sweep ended the Docker
  worker's running verifies. Rejected: a topic of its own for drafts (a wire change that a later step makes useless) and a
  second consumer group (both workers would get every command).
- **A stopping worker answers for a draft** as for a review, on both arms (`ReadOnlyRunShutdown`).
- Design: [the step 1 design](superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md).

**Amended 2026-12-17 (the factory on Kubernetes, step 2, branch `feat/k8s-publisher-pod`).** Live-proven the same day on a local
kind cluster with a stand-in agent ([record](factory/M5-K8S-FIX-ACCEPTANCE.md)).
- **A run that pushes gets a third pod, after the agent's.** A policy selects whole pods, so a publisher beside the agent
  would need a pod of its own from the start and a disk that two nodes can mount. The operator chose the later start: the
  disk can be ReadWriteOnce, which every storage class has, and the write credential's Secret is
  made only after untrusted code has ended. The clone's Secret holds the same token and goes as the agent starts.
- **Publishing is a step of the port** (`RunRuntime.publish`, `PublishEnd`), not part of salvage. An arm whose publisher
  runs beside the agent answers `BESIDE`. "Not started" and "not known" are different ends: only the first may be retried.
- **The handoff is behind one seam** (`HandoffStore`), a claim per run by default. An object store is step 8.
- **Rejected:** a publisher beside the agent on a shared disk; a claim kept for the next run; following the publisher's
  log live (nothing reacts to a line, and a broken stream can lose one).
- Design: [the step 2 design](superpowers/specs/2026-12-17-factory-on-kubernetes-step-2-design.md).

**Amended 2026-12-17 (the factory on Kubernetes, step 3, branch `feat/agent-internet-setting`).** Live-proven the same day on a local
kind cluster with a stand-in agent ([record](factory/M5-K8S-INTERNET-ACCEPTANCE.md)).
- **What the agent may open is a setting of the repository**, not of the deployment: as installed, off, a list of hosts, open. Both
  a list and open are offered, because the operator asked for both. As installed is stored as nothing.
- **An approval covers it.** It is in the preparation's binding when set, and a save counts as a change of the build setup, so a
  written plan that still waits is refused (`draft_setup_changed`).
- **On Kubernetes the way out is a pod of its own**, not a second proxy in the pod that holds the model credential.
- **Only runs that write code get it.** Reviews read what strangers wrote, so they stay closed.
- **Rejected:** a setting in the repository's `.codespire` file (the agent's own branch could change it); one setting for the
  deployment; a wildcard inside a name.
- Design: [the step 3 design](superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md).

**Amended 2026-12-18 (the factory on Kubernetes, step 4, branch `feat/k8s-held-builds`).** A work item's first build runs on
this arm.
- **The arm is a `PublicationRuntime`.** A held unit is a step 2 unit whose late pod is a gate: `spire-publish-held
  --agent-ended` prints the checkpoint and pushes nothing.
- **A held build is parked.** After the gate every pod, Secret and policy is deleted (`PublicationRuntime.park`). The anchor
  and the claim stay, so a build that waits for days holds one small disk and no credential.
- **The hold and the permit are on the anchor**, as annotations. A worker that never saw the build reads them there, and
  publishes from the stored unit. The permit is written before its pod, so a pod that is gone later is known to have been,
  and no second one is made for a publication that may have pushed.
- **A publication never reads the cancel mark**, and a cancel leaves the publisher pod of a permit. The watchdog cancels every
  abandoned held unit at each sweep; whether a build may publish is the database's answer.
- **Work that can no longer be published is released after a set time, on both arms** (`spire.run.held-retention`, 7 days;
  operator decision 2026-12-18). A row says which arm holds its unit, so a worker of another arm leaves it alone.
- **A build that continues earlier work** (a later plan step, a retried build, or a land fix on the delivered branch) is its own kind of lane work,
  `CONTINUED_BUILD`, refused here as `kubernetes_cannot_continue_a_build` until step 6.
- **A build that continues** (amended 2026-12-19, step 6). A later plan step and a retried build read the previous
  run's handoff, which is a parked unit's claim that no pod holds. The new unit's `fetch` init container mounts it
  read-only as a volume of its own name; the agent, the gate and the publisher never mount another run's volume, and
  `UnitRefusals` refuses any other shape. The claim is one node's at a time and pod U must be on pod P's node, so pod P
  mounts the claim too, in `seal` only, and the scheduler places it; reading the claim's node from an annotation was
  rejected (it exists with one binding mode only, and the Role would not grow). Copying the checkpoint was rejected:
  the old claim must stay until the new build is ready anyway, and a copy needs one more pod. A parked unit is found by
  its anchor alone, so the port has `checkpointReadable`: the run worker asks it where it asked only whether the unit
  is found, and both arms then act alike (a step fails `CHECKPOINT_MISSING`, a retry starts from the base). A land fix
  needed nothing: it clones the delivered branch. `LaneWork.CONTINUED_BUILD` stays for an arm that cannot do this.
- **Rejected:** keeping the agent's pod alive while held (a paid pod, code and a clone token in memory for days); the gate
  beside the agent (its pod would need the forge); a hidden ref on the forge (it changes what "held" means).
- **When an item is over** (amended 2026-12-19, step 6). The run worker gets one command, `HoldWorkRun`, for a retired
  item, a takeover and an ended pull request. A Stop at a gate and a failed retry sent it nothing (seen live,
  2026-12-18), and that build kept its claim until the ticket was closed. The orchestrator now writes the same hold
  when an item becomes `stopped`, `failed` or `not_eligible`, and when a land fix is handed over: from there only a
  readmit goes on, and a new generation reads no older run. The rule is by status and never by milestone, and an item
  that waits for an answer is never held, because Retry build starts from the build that waits. The work is kept for
  the retention and not released at once (operator, 2026-12-19): no wire change, any roll order. A hold for a run at
  its checkpoint is sent for one hour (`spire.work-hold-resend-seconds`), at least once, and again for an hour after a
  takeover or a closed ticket: a run that the worker retired by itself
  answers nothing, and its hold was sent every 5 seconds for ever after every merge of an item with a retry or a step.
  *Amended 2026-12-25 (artyomsv/code-spire#755; live-tried in part):* an item that stopped at a limit can go on now (ADR-045), so
  `stopped / policy_cap_reached` keeps its builds for the item's own approval lifetime, counted from the stop. Then
  `WorkLimitStopExpiry` writes the hold. From then on the build store may be deleted, because the run worker does not report
  when it removes a held build; a raise that needs a checkpoint in a deleted store is refused (`limit_build_ended`). A readmit writes it at once for the builds of the older generation. All other
  stops hold as before.
- **A permit's lifetime is a setting** (2026-12-18, `spire.work-publication-permit-seconds`, 30 to 3600). It was 30
  seconds in code, enough for a publisher container that already runs and too short for a pod that must start, mount a
  disk and clone. The default stays 30; the chart sets 300 with its run worker. Rejected: a lifetime sent by the run
  worker (the orchestrator would trust a number from the arm it limits), and a lease that starts when the publisher
  starts (the publisher's clock would decide its own authority).
- Live proof up to the verify gate: [the step 4 acceptance record](factory/M5-K8S-HELD-ACCEPTANCE.md).
- Design: [the step 4 design](superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md).

**Amended 2026-12-18: verify (the factory on Kubernetes, step 5).**

- **A verify attempt is two pods and a claim of its own** (operator decision 2026-12-18). The prepare pod needs the
  forge: a bundle holds only `base..head`, so the base is cloned with the read credential, which is the machine token
  that can push. A network policy selects pods, so the credential and the agent's code never share a pod, a policy or a
  mounted volume at one time. The cost is one claim for the minutes of a verify (the default quota is now 13 claims).
- **The checks pod is made only after the prepare credential is gone.** The Secret is deleted by name, the prepare pod and
  its policy are deleted and waited for, and a delete that cannot be done ends the verify with no check.
- **The checks are init containers and the last is the pod's container.** The kubelet gives the order and the stop at the
  first failure; the arm adds no container.
- **Checks have no network by default** (operator decision). Their pod's policy opens DNS only, because the seal needs a
  control that answers. Docker's checks keep the default bridge; the two arms differ, and the documents say so.
- **The repository's setting "What it may open" governs the checks too** (operator decisions 2026-12-18, design
  docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5b-design.md). One setting, because a check runs the code
  that the agent wrote. A list or Open gives the attempt a web proxy pod of its own, made after the prepare credential is
  gone and before the checks pod, with no placement rule: a check holds no credential. Off closes the checks on both
  arms. With no setting each arm keeps what it did, so an upgrade breaks no Docker install whose checks download. The arm
  sets the proxy variables and the Java proxy options, because a JVM reads no proxy variable. The sites a verify opened
  are not stored yet.
- **A permit's lifetime is a setting** (`spire.work-publication-permit-seconds`, 30 to 3600; 300 from the chart): a
  publisher pod's start and clone do not fit in the 30 seconds that a running publisher needed.
- **Rejected:** one pod with a fetch proxy that closes (it needs a proxy pod, and an `emptyDir` over its limit evicts
  the pod); a mirror of the base on the handoff claim (every held build pays for a whole history, and the gate stops
  being a pod that only reads).
- **Not supported then:** two build-lane workers on one run namespace. Changed on 2026-12-24, below.
- Design: [the step 5 design](superpowers/specs/2026-12-18-factory-on-kubernetes-step-5-design.md).

**Amended 2026-12-22 (artyomsv/code-spire#668, several factory runs at a time).** One run worker may have several held
builds, checks and pushing runs in the run namespace at once (ADR-050, amended the same day). The arm needed no change:
every object is named for its run, and one build has one user at a time (artyomsv/code-spire#667). The run namespace's
quota does not grow by itself: raise it before the number of slots, or a run fails `quota_exceeded`.

**Amended 2026-12-23 (artyomsv/code-spire#682, a way to the build store).** The gate pod sends a finished build to the build store of
ADR-053. A store on a public address and port 443 or 80 needs no rule. For another one the chart has
`runWorker.runs.egress.store`: a block and a port, or a namespace, pod labels and a port, because some network plugins never match a
pod of the same cluster by an address. The rule is on the pods that run trusted code only: the proxy pod, the gate, the publisher and
the pod that prepares a check. It is never on the unit pod, a web proxy or the checks. The chart and the run worker refuse a block that holds a whole
private range, or that is loopback or link-local. The gate's `/tmp` limit grew by the size of four of the largest bundles, because a pod over its limit
is evicted: two for each of its two phases (the proof, whose files go first, and the upload), and two more because a proof can need more.

**Amended 2026-12-24 (artyomsv/code-spire#678, a worker that drains; live-proven 2026-12-25, docs/factory/DRAIN-ACCEPTANCE.md).** A run worker can be asked to finish before it is stopped, on both arms;
the chart asks since the next amendment. The question and the answer are files in `/tmp/spire-drain` of its container, a directory
that only the worker's own user can enter, and each call has one of its own in there. So there is no port and no credential for it. A drain is not a stop: runs end
in their own time, and only new work is refused, before its claim and without an ack. The worker leaves its consumer groups, because a paused channel keeps its partition
and a record that waits there fails it. A permit is still used, because it ends in minutes and there may be no other worker. What is in hand is counted in memory, and so is a run or a check that
this worker finished and whose result the broker has not taken, and a publication whose end this worker has not settled. The other rows of the outbox tables are not asked: they belong to every
worker. When the broker stays away, the time of the caller ends the drain. The next worker sends a stored result; the result of a `/fix`, a manual run, a draft or a review is not stored, and is lost. The cancel
of a run on the build lane is stored at the orchestrator and sent until that run ends, for one day at most, because no worker may be up to read it. A review run's cancel is sent once. The other way, a
control topic that a new worker reads from its start, would give it every old permit and hold too.

**Amended 2026-12-24 (artyomsv/code-spire#678, a deploy on Kubernetes drains; live-proven 2026-12-25 on local kind, docs/factory/DRAIN-ACCEPTANCE.md).** The chart's `preStop` hook asks for the drain, and the new pod is
ready before the old one gets its stop. The time covers the longest run by its time limits (5973 s at the defaults, and the chart gives 6000), so a deploy does not cut a run that stays inside them, and the worker
refuses to start with less, because a drain that is too short looks as if it worked. The price is the quota: two workers are at work together, so the chart counts every slot
twice, and the pods of the new worker's self-check. A missing value is no drain, because `helm upgrade --reuse-values` brings a quota that has no room for two.
The kubelet renews no token in a pod that is ending, so the pod has a projected token that lives six times as long as its whole ending.
A restart by a probe has 90 seconds of its own: it must not wait as long as a deploy. The hook runs there too, and Kubernetes does not tell it why. A worker whose own liveness is down does not drain.
One that is live again by then does, and can use the whole time, so its runs are cut. The cost: those runs are reported about 10 minutes later, and each result that only the worker's memory holds (a `/fix`, a manual
run, a draft or a review) is lost. Rejected: a right to read its own pod (a new Role in the release namespace, for a rare case); to guess from the times of the last probes (a wrong guess would cut every
build of a real deploy); and an `exec` probe that counts its own failures in a file which the hook reads. That one can tell the two apart, but it replaces the probe that decides whether running builds die, for a rare case.
A stop has 90 seconds everywhere: after a drain, at a restart by a probe, and on Docker. It had 60. Measured on 2026-12-25 with the broker away: 36 seconds, and 75 with a read-only run at work. A Kafka producer
has 2 seconds for its close (twice that at most), and only the one for the results of runs has 10. Sign-ins and reviews share one deadline. The builds are interrupted after 52.5 seconds at the latest (55.5
when a probe restarts a pod that has a drain), if the runtime answers. The closes have the rest. All of them at twice their time are 40 seconds, and the consumers come on top, so a kill can
still come there. It can lose a result that was being sent again, the result of a refused run and the end of a transcript. More time was not chosen for that, because a dead worker would hold its leases longer.

**Amended 2026-12-24 (artyomsv/code-spire#679, work goes to a worker with a free slot; live-proven 2026-12-25 with two workers on local kind, docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md).** One total for all workers sent work behind a full worker, and the
runs of a draining worker blocked the new one. Now each worker lists the runs that hold its slots, and a listed run counts against that worker only.
- **The list is a table (`run_worker_hold`), not a mark on each effect.** When an id leaves the list, something must still say that a worker had it, or the command counts again
  as one that nobody took.
- **A run of a dead or stopped worker counts against the total until its row closes.** Its pods stay for about ten minutes and fill the quota, and a new build beside
  them would fail. `stopped` is in the status for this: a draining worker says 0 slots too, and its runs do not block the new one.
- **A finished build counts against the total, also while a worker still lists it.** Its thread is about to end, and its check may go to any worker. Counted on its own worker it reserved
  nothing when that one was full or drained, and two slots when two workers listed it. `SlotCountStatesTest` goes through every small state.
- **The worker is chosen inside the claim, under its lock, and written in the same transaction.** Chosen after the commit, two orchestrators could fill one worker.
- **The broker is asked how many partitions the topic has, before each claim** (`WorkTopic`, amended 2026-12-25). A worker's list can be older than a topic that was made again with fewer
  partitions, and a send to a partition that is gone blocks for a minute and ends as uncertain. The producer is not asked: its answer is up to five minutes old. The question has 2 seconds and is outside the
  claim's transaction and the queue's lock. No answer costs only the choice: the command goes by its key, with no worker stored, and it is still sent once.
- **The partition is stored, and the slots count for its present owner.** The name of the chosen worker is wrong after a rebalance: the command goes to the worker that reads the partition then.
- **The run worker raises the partitions, and only when it is told to.** The first client may have made the topic with one. An existing Docker setup needs no new right at its broker.

**Amended 2026-12-25 (artyomsv/code-spire#679, several run workers at work; live-proven the same day with two of them on local kind, before the last repairs of the review, docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md).** What a worker does for a dead one must not harm a living one.
- **The chart has `runWorker.replicas`, from 1 to 12, and 1 by default.** 12 is the number of partitions, written in one place. One more worker would read nothing, without a word, so the render refuses it. The quota check counts every
  worker twice: after a whole deploy all the old ones may still drain, and without a drain each one that stopped leaves its pods for about ten minutes, which no deploy waits for. It counts one self-check: a deploy starts one new worker at a time.
  One worker without a drain is counted once, and its self-check is not. Such a quota was always accepted, and an update that keeps its values must go on with it. *Rejected: `maxSurge: 0`.* A new worker that refuses to start would then cost an old one.
- **The workers are spread with `topologySpreadConstraints`, as a wish.** A node that is full or cordoned still counts in the spread, so a rule could leave a worker waiting although another node has room. *Rejected: the preferred anti-affinity that the units use.* It counts the old pods too, which can drain for
  100 minutes. With `matchLabelKeys: [pod-template-hash]` only the pods of the same version count.
- **A `PodDisruptionBudget` with `maxUnavailable: 1`.** Two workers can be on one node, and one node drain would take both at once. The budget counts ready workers and not finished ones: the second may go when the replacement of the first is ready, while the first still finishes its work. When no other node has room for the replacement, the drain waits. *Rejected: `minAvailable: 1`.* With one worker it would block every node drain. `AlwaysAllow` for a
  worker that is not ready, or a worker that never starts would do the same.
- **A seat sign-in stays with the worker that started it,** because the key is in its memory.
- **A recovery settles builds first, sends their results, and ends publications last.** A publication can take many minutes, and nothing else may wait for it. The two are read with a limit each, so that neither
  hides the other, and work of living workers is not in the list. *Rejected: publications first.* The report of a dead build would then wait for them.
- **The watchdog lists the units again when it finds no lease.** Its first list can be older than the end of a run in another worker. *Rejected: the leases read first.* That needs a second rule for what a lease that went away
  means, and the list of the units already says it.
- **A worker that has said "drained" takes no permit and takes over no publication, and neither does one that stops.** The stop would cut it. It waits four seconds, so that a living worker can claim the permit first, because a declined permit is refused to every worker. The wait is there in a stop
  too: on Kubernetes the stop follows "drained" at once. A drained worker that has no stop yet waits twice as long after each permit of the delivery that came back as `publisher_not_ready`, so that a slow living worker gets its turn. Only such a return makes the wait longer. Then it declines the permit through the table that a silent build store uses, so the orchestrator sends another.
  *Rejected: to leave the permit alone.* Each worker reads `cs.run-control` from its own start on and a permit is sent once, so the next worker would never see it.
- **A permit is tried again when the runtime or the database gives no answer,** by a living, a drained and a stopping worker, until the permit ends, for 5 minutes at most, and never once a publisher may push. After a fault, or a wait for the permits before it, that took half of the permit's life, a living worker gives it back too instead of claiming it, because a publisher needs time to start. That has a cause of its own (`fault_before_the_claim`), so it does not make a later wait for a living worker longer. Nobody else knows of a permit that was
  not claimed: no row names it, so no recovery goes on with it. *Rejected: a row for each permit that arrives.* The database is one of the two that may be away.
- **Open: the late answer.** The orchestrator stops an item at the end of its permit, and a takeover comes later than that. Waiting longer would open the pull request of a push that landed, and would hold every failed
  delivery for that time. It was not decided (docs/UNVERIFIED.md, "Several run workers on Kubernetes").

**Amended 2026-12-24 (artyomsv/code-spire#677, a check names its worker).** Two run workers on one run namespace, or on one Docker daemon,
do not harm each other's checks and publications. A second one gets work of its own when the topic has a partition for it (artyomsv/code-spire#679, above). Two of them ran live on Kubernetes on 2026-12-25, and on one Docker daemon on 2026-12-26 (SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md).
- **The check's own row carries the owner and its sign of life** (`work_verify.owner_id`, `owner_seen_at`). The heartbeat of the leases
  renews it. A worker ends its own checks, and those of its arm's builds whose owner was silent for `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS`, after one
  conditional update that makes it the owner. A worker that stops gives its checks up, so the next one ends them at once.
- **The watchdog asks the database and not its own memory.** It takes the lock of the held build, looks for a user in any worker, and stops the
  build while it has the lock. A check or a publication that is claimed meanwhile waits for the end of that stop. A silent check counts as used until
  a worker took it over, or for 12 stale times when no worker does. After that time a worker with the build lane off ends it too, when its arm holds the build.
- **Rejected: a table of workers.** A second row about the same process can disagree with the first, and a missing row could mean a dead worker
  or one that did not write it yet.

---

## ADR-051 — Chat models and their prices come from a public catalog file

**Status:** built on branch `feat/ai-catalog` (2026-11-20), not yet merged or live-proven. Design:
[the AI catalog design](superpowers/specs/2026-11-20-ai-catalog-design.md), revision 2. Amends ADR-018's
"models and prices are operator-entered, never hard-coded": the operator may still enter them, and a public,
reviewed file supplies the rest.

**Note (2026-11-20):** with ADR-018 as amended the same day, a catalog model is chosen as the default review
model or a repository's review model, never on a provider. "Use catalog" deletes an in-use manual model only
when the catalog entry it shadows is of the same vendor, and a catalog entry's alias counts as a use of the
manual model that shadows it.

**Context.** Every install typed each model, its rates in millicents and its API dialect by hand into Settings →
LLM → Models, and prices drifted. Claude Code's model offer was a hand-kept `models.json` baked into its image.
The schema had no context window, no capabilities and no 1-hour cache-write price.

**Decision.**
- **One file:** `ai-catalog/v1/catalog.yaml`, with the format, parser and validator in the Apache-2.0 module
  `spire-llm-catalog`. CI parses it strictly (an unknown field is refused) and adds two rules against `master`:
  a model is never removed (it becomes `RETIRED`), and a changed price changes `observedAt`. Every price carries
  `sourceUrl` and `observedAt`; none is recalled from memory. `ai-catalog/` has a code owner.
- **Read from a URL:** `SPIRE_LLM_CATALOG_URL` (default: the file on `master` through raw GitHub; `none` turns it
  off) every `SPIRE_LLM_CATALOG_REFRESH_INTERVAL` (default `6h`; `off` reads once at startup). A default on
  purpose and an exception to "no defaults for environment values": the file is public, not a credential.
  Redirects are refused, the body is capped at 1 MiB, and an invalid or unreadable file never replaces the one in
  use. The app parses leniently, so an older install reads a newer additive `v1` file.
- **Kept in one row, held in memory:** `llm_catalog_state` (V117) holds the last good document. The resolver
  loads it synchronously on first use (else the copy built into the image), so no price is asked of an empty
  catalog. A new file is announced on `llm_catalog_changed`, and every instance swaps to it. With the URL `none`
  the built-in copy is used in memory only, and the row is never written.
- **One resolver, manual first:** `LlmModelCatalog` answers price, enabled, dialect and vendor by name. A manual
  model shadows the whole catalog entry it names, by id or alias, even when switched off. A fault reading the
  manual tables is UNKNOWN / `CatalogueUnavailable`, never the catalog's answer. `RETIRED` disables a model for
  new runs and keeps it priced. "Use catalog" deletes a shadowing manual model even while a provider names it.
- **Claude Code's offer is the resolver's** enabled `anthropic` models (`HarnessPolicy.offersFromCatalog`), at the
  thinking levels of the entry's optional `harness` block (amended 2026-12-14; until then it offered none). A manual
  model takes the levels of the same vendor's entry it names, because it has none of its own. Another
  vendor's name is refused `model_not_run_by_harness`. Its image carries no model label. Codex still reads its image label.
- **Not in the catalog:** free-form request parameters and the `NONE` output parameter (manual models keep both),
  so a remote file cannot add keys to a vendor request or lift the output cap.

**Consequences.** A model or price change is a merged pull request. The ledger has one rate per token type, so
long-context tiers and the 1-hour cache-write price are recorded, not charged (docs/UNVERIFIED.md). `cacheWrite1h`
needs a token type and a harness that reports cache lifetime before it can be charged.

---

## ADR-050 — Reviews may run on a harness, on the run-worker's own lane

**Status:** step 4 of harness reviews, the plumbing, merged to master with PR #367, 2026-11-01. Step 5, first
reviews (the "Step 5" part below), merged to master with PR #368 on 2026-11-02; its live proof was made on 2026-11-01 (docs/factory/HARNESS-REVIEWS-5-ACCEPTANCE.md), and
what it did not reach is proven by tests only (docs/UNVERIFIED.md). Step 6, re-reviews (the "Step 6" part below),
merged to master with PR #370 on 2026-11-03; its live proof was made on 2026-11-02 at `4a02f003`
(docs/factory/HARNESS-REVIEWS-6-ACCEPTANCE.md), and what it did not reach is proven by tests only (docs/UNVERIFIED.md).
Step 7, replies (the "Step 7" part below), merged to master with PR #371 on 2026-11-04 as `88d5f745`; its live
proof was made on 2026-11-03 (docs/factory/HARNESS-REVIEWS-7-ACCEPTANCE.md). Step 3, the credential proxy (the "Step 3"
part below), merged to master with PR #394 on 2026-11-10 as `a36424c0`; its live proof was made on
2026-11-09 and re-checked on the final code on 2026-11-10 (docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md). Step 3b,
Claude Code reviews on an API key (the "Step 3b" part below), is on PR #404; its live proof was made on 2026-11-12
(docs/factory/HARNESS-REVIEWS-3B-ACCEPTANCE.md). Supersedes ADR-018's rule for a review that runs on a harness: such a review's call is not
brokered to the review worker as an `LlmCredential`; it runs as a factory run.

**Amended 2026-12-23 (artyomsv/code-spire#671, work waits for a free slot).** The orchestrator sends a draft, a build of a
work item or a check only while the run workers have a free build slot, so the queue is the database and not Kafka.
Each run worker reports its slots every 30 s; a worker that is silent for 90 s has none. In use are the runs with no end
yet, the finished builds whose result is not applied yet (their check is about to wait) and the checks with no answer yet, each for a limited time, because a slot that never comes back is worse than one run
too many. The order is: a check, a build that continues an item, a first build, a draft; the repository with the fewest in
use; the oldest. A row moves up one rank every 30 minutes with no upper end, so nothing waits for ever. The claim tries
an advisory lock and never waits for it: the next pass comes in seconds, and a wait inside a claim could deadlock with
the row locks it holds. A `/fix` and a manual run are sent at once, because a person waits for them, and they count.
A pass ends at the first claim that finds no slot, because a slot that becomes free a moment later belongs to the row that
missed it. While no worker has ever reported there is no limit, which is what an install with an older worker needs. Rejected: a number of
slots in the orchestrator's own settings, because it would drift from the workers'; and priorities in Kafka, which has none.

**Amended 2026-12-25 (artyomsv/code-spire#680, a place in the line; live-proven 2026-12-26 with two Docker hosts on one PC, not for a later step).** A check, a later step or a retry goes only to a host that can read the build before it. When that host has no free slot, this row waits and the rows behind it go on: the
one exception to the order of the line. The wait for a free slot there has no end. Only the wait for a host that takes no builds has one, `SPIRE_FACTORY_HOST_WAIT` (60 minutes), counted while another host does take them. Reviews have no place: any worker can do each of them.

**Amended 2026-12-22 (artyomsv/code-spire#668, several factory runs at a time).** The build lane has a named pool too,
`build-runs`, with `SPIRE_RUN_BUILD_CONCURRENCY` slots for each run worker (default 1). A specification, a plan, a build,
a `/fix` and a check each take one slot, whatever their kind. The lane is unordered: each run has one execute command, and
a check is sent after the result of its build, so no two commands need an order. The two lanes never share a slot, and
control stays on the default executor, so it waits for neither. **A stop.** The library interrupts the threads of a named pool after `shutdown-timeout`
(5000 ms here; its default of 60 s was the whole stop grace then). An interrupted wait looks like a run that failed, so a build,
a `/fix` or a check that a stop interrupts is left as a killed process would leave it (`WorkerStopped`): no result, no
removal, no change of a row or a lease. The next worker reports it, as before. A `/fix` whose result is decided is not
left: its unit is removed next and nothing else names the run, so the stop waits for its report, as for a review's. Rejected: a stop that lets running builds
finish, because it needs a longer grace and a second worker (a later part of artyomsv/code-spire#666); and a number
of slots for each kind of run, because the limit is the machine's and each kind takes the same room.

**Amended 2026-12-22 (artyomsv/code-spire#662, no API key in an agent).** Replaces "Which units" of the "Step 3" part
below where they differ. `spire.run.credential-proxy.mode` defaults to `ALL` on every arm. A run on an API key whose unit
would have no model proxy (the mode, egress `off`, or a harness with no route) no longer runs with the key in its agent: the
run worker refuses it, `credential_proxy_required`, before a container or a secret exists. An API key is shared by every run
it pays for, and the agent runs code that could send it anywhere. A subscription seat is not refused: its file holds no
refresh token. Rejected: a warning in place of the refusal, because nobody reads it before the key is gone, and a setting
that allows the old behaviour, because it would be set once and forgotten. A Docker build keeps its package downloads
through a web proxy of its own (docs/factory/RUN-TOPOLOGY.md §6B.3).

**Amended 2026-12-02 (PR #485, seat limits).** A seat that reaches its vendor limit rests until the vendor's reset; an API key that answers 429 is not rested (operator decision B). When every seat rests, a harness review is refused with the reset time and never falls back to a key. See docs/CONTRACT.md and docs/superpowers/specs/2026-12-02-seat-limits-and-usage-view-design.md.

**Context.** The operator wants a repository to be able to review with an agent harness (Codex on an API key or a
ChatGPT seat) instead of one API call: the agent can read the repository, and a seat costs nothing per token. The
design is [the harness reviews specification](superpowers/specs/2026-10-30-harness-reviews-design.md) ("Final
design review", "After step 2") and the [step 4 plan](superpowers/plans/2026-11-01-harness-reviews-4-review-runs.md).
ADR-029 forbids harness runs inside `spire-review-worker`, and the run-worker executed one run at a time, so a
review behind an hour-long build would wait an hour.

**Decision.**
- **A review run is a factory run of a review kind.** `RunKind` gains `REVIEW`, `RECONCILE` and `FOLLOWUP`, one
  per review call. V107 admits them and makes such a row name its review, its call slot and its pull request, with
  `base_commit` the head it reads; no other kind may carry a call.
- **Its own lane.** `ExecuteReviewRun` rides `cs.review-runs`, read by a second consumer in the run-worker (group
  `spire-run-worker-reviews`) on a bounded pool of its own, `SPIRE_RUN_REVIEW_CONCURRENCY` (default 2) per
  run-worker instance. Across replicas the cap scales with them and needs `cs.review-runs` partitions at least the
  replica count. A long build never delays a review. The lane reads from `earliest`: a command sent before the
  group's first assignment, or onto a new partition, is still run, and the execute and cancel claims make the replay
  safe.
- **Read-only.** The unit is ADR-049's read-only topology: no write credential, `spire-publish-none`. The clone
  credential is the REVIEWER account's, never the factory's; init clones, the agent never holds it.
- **A bigger answer, never a lost one.** A review's artifact cap is 256 KiB (a draft's stays 32 KiB), carried to the
  publisher as `SPIRE_ARTIFACT_MAX_BYTES` and sent in ordered parts so no outcome line exceeds 64 KiB. An answer
  over the cap comes back as `RunReviewArtifact` with `overCap` and no text: charged, and a degraded review.
- **Charged once, under the review.** The run plane's `RunCharges` skips review kinds. `ReviewRunCharges` records
  one charge with `ChargeCall.forReview` under `CallRefs.of(reviewId, callSlot, kind)`, with the paying member's
  `credential_ref`, priced unmetered on a seat; the Runs list shows a dash for a review run's cost.
- **Deterministic, cancellable.** The run id derives from the pull request, the head, the kind and the slot, so a
  redelivered dispatch is dropped by the worker's execute claim. A supersede (from `cs.events` on its own group,
  offset latest) ends a review ROUND, not a commit, because a forced re-run supersedes round N and requests round N+1
  on the same head: it cancels the live review runs of the round it ended, read from the review's stream at the
  supersede's own position. A closed pull request cancels every live review run. Both send `CancelRun`, never
  `CancelReview` (ADR-013). A run still being funded has no row to cancel, so dispatch and cancellation share one
  advisory lock per review: `ReviewRunAdmission` refuses the run (`review_run_cancelled`) when `review_status.pr_state`
  is not `OPEN` or V108's `review_run_superseded` has ended its round or a later one, and inserts the row in the same
  transaction; the send follows the commit. Every call names its round (`ReviewRunBinding.round`, a reply the current
  one). A close writes no record, because a reopened pull request keeps its review id. Step 7 changes this for replies:
  a supersede neither cancels nor refuses a reply run, only a close does (the "Step 7" part below).
- **A review's wall clock** (`SPIRE_FACTORY_REVIEW_WALL_CLOCK_SECONDS`, default 900) may not exceed a build's;
  startup refuses otherwise, since the run-worker would refuse the unit after it was paid for. Amended 2026-12-04
  (review quality increment 6c): it is the base, and a harness review run scales with its diff to
  `SPIRE_FACTORY_REVIEW_WALL_CLOCK_MAX_SECONDS` (default 1800, between the base and a build's bound): 3 s per KiB, a
  truncated diff the ceiling. While its REVIEW or RECONCILE run is in flight (within that run's own wall clock, kept on
  its row, plus 10 minutes) the review raises no REVIEW_STUCK.

**Consequences.**
- The agent of a review run held the model credential, as a factory agent does, behind the step 2 egress network.
  The operator deferred the credential-injecting proxy (step 3) to just before fork pull requests: a same-repository
  pull request is opened by someone with write access already. Step 3 (below) now gives a review run's agent a
  placeholder; step 8 (below) reviews fork pull requests on the harness, only behind that proxy.
- The reviewer account's token, which can post, enters the unit's init container: this crosses ADR-038's
  two-authority split, recorded in docs/UNVERIFIED.md until a read-scoped clone token exists.
- A supersede missed while the orchestrator was down leaves a run that finishes and is charged: a cost, never a
  wrong review.
- `review_run_superseded` keeps one row per review, its newest ended round, raised and never lowered, so a late
  listener cannot reopen a newer refusal. It grows with reviews and needs no sweep.

**Rejected.**
- **Running the harness in the review worker.** ADR-029: the review worker holds forge clients and no sandbox.
- **Review runs on the build lane.** Few slots, and a build holds one for up to an hour: a review would wait behind
  a build.
- **Charging the run plane and the review both.** One call would count twice against the cap.

**Step 5: first reviews on a harness** ([step 5 plan](superpowers/plans/2026-11-01-harness-reviews-5-first-reviews.md),
"Changes after the plan check" included).
- **One "Review with" choice per repository.** V109 adds `review_harness`, `review_harness_model`,
  `review_harness_effort` and `review_harness_pay_with` (`API_KEY` or `SUBSCRIPTION`). The CHECK
  `repository_review_harness_whole` keeps them whole or absent and refuses a harness beside
  `review_llm_provider_id`. `RepositoryRegistry` refuses a harness with no agent image
  (`spire.factory.agent-image.<harness>`) or no model before the write. Settings → Repositories → Settings →
  Review with offers Harness, Pay with, model and thinking level.
- **First reviews only.** On `ContextAssembled`, `ResultSaga` asks `HarnessReviewStart`. A repository with no
  harness, or a re-review (a prior round was posted, `ReviewProjection.priorRunFor`), takes the API path as before:
  re-reviews stay on the API until step 6, which brings the prior findings a harness re-review needs.
- **Forks were refused until step 8.** A fork pull request, and one whose fork status is unknown
  (`PushTarget.fromFork()` not `false`), was refused with `fork_pull_request_not_reviewed_on_harness`: the agent
  would have run the fork's code beside the model credential. Step 8 removed that reason; see "Step 8" below. A refused dispatch is refused with the dispatch's own reason
  (`review_run_target_unavailable`, `subscription_unavailable`, `model_pricing_incomplete:…`, and the others
  `ReviewRunDispatch` and `RunFunding` give). A refusal sets the review `refused`, records `RecordFailure` under phase
  `harness-review`, writes `review_status.harness_refusal` (`<harness>: <reason>`) and raises a
  `REVIEW_HARNESS_REFUSED` attention warning. Nothing falls back to the API or to another harness.
- **Only a request that cannot be composed refuses a start.** A failure building the run's request (its prompt) is
  refused with `harness_review_start_failed` and the attention row above: thrown, it left #93 `reviewing` with no run.
  A dispatch that throws is not refused, because it may throw after its command reached the broker (an ack that timed
  out, then a failed `dispatchUncertain` write), and a terminal refusal would drop the paid run's answer at the
  stale-run guard. Its exception fails the start message, which dead-letters, and the review stays `reviewing` for the
  answer; one that threw before publishing has no answer coming and shows as `REVIEW_STUCK` beside its dead-letter
  row. `939a1277` refused both; `de7a905f` narrowed it (review of PR #368, code-quality/M-2), and
  `HarnessDispatchFailureTest` holds it.
- **The prompt.** The repository's REVIEW prompt's system text, then the four locked lens bases
  (`PromptCatalog.reviewLenses()`, added 2026-12-03 by review quality increment 2a; increment 2b puts the
  repository's lens additions under each base; a re-review puts the RECONCILE system text after them), then a preamble (the pull request, the checkout of its head, the diff command against
  the target branch, five working rules, and the artifact as the answer), then
  `PromptCatalog.lockedSystemSuffix(REVIEW)` (the security clause and the findings contract), a line that maps the
  contract's "respond" and "diff hunks" onto the run, and a last line that asks for no verdict: the verdict is
  decided from the findings, as for an API review. The template's body is not used, and the run command carries no
  diff (ADR-011).
- **Rules from the target branch.** The dispatch sets the execution's `protectedBranch` to the pull request's target
  branch; the run worker's init receives it as `SPIRE_FETCH_BRANCH` and keeps it as `refs/spire-base/<target>`. The
  agent diffs against `git merge-base refs/spire-base/<target> HEAD` and is told to read `.codespire`, `CLAUDE.md`,
  `AGENTS.md` and the rule files they name with `git show refs/spire-base/<target>:…`, because the commit under
  review must not rewrite the instructions reviewing it (docs/REPO-RULES.md). A review with no target branch is
  refused before funding (`review_run_target_unavailable`).
- **No assembled context yet.** The agent gets no linked issues, Confluence pages or code knowledge; it reads the
  repository itself. The design puts context in a read-only volume written by init, and that volume does not exist;
  the prompt travels to the agent by environment variable, where the design forbids context. Context moves to step 6
  with the re-review's prior findings, which need the same volume.
- **The answer takes the API review's outcome path.** `HarnessReviewResults` replaces `RecordingReviewRunResults`.
  A `RunReviewArtifact` of the current round is parsed by `FindingsParser` into a `ReviewGenerated` (an over-cap
  answer becomes a degraded review with a summary) and handed to `ResultSaga.acceptHarnessOutcome`, which runs the
  existing `onReviewGenerated` (corpus, filter, verdict, `PostComments`) behind the stale-run guard. It is never
  charged there: `ReviewRunCharges` already charged the run under the review's call slot. An answer or a failure of
  an ended round is dropped. The agent image honours `SPIRE_ARTIFACT_MAX_BYTES`, so a 256 KiB answer is not cut at
  32 KiB.
- **A failed run is not retried.** `RunFailed` becomes `ReviewFailed` with retry budget 1 (a cancel of the current
  round reads `Harness review run cancelled`); the operator re-runs the review. It is never `credentialRejected`:
  that flag marks the reviewer's forge account, and a refused seat is marked by the run plane's credential feedback.
- **The review page links its run.** A review run's row carries its `review_id`; the review page shows the harness
  run with its status, and run detail names the review kinds in words.

**Step 6: re-reviews on a harness** ([step 6 plan](superpowers/plans/2026-11-02-harness-reviews-6-re-reviews.md),
"Changes after the plan check" included).
- **Every review of a harness repository runs on it.** `HarnessReviewStart` no longer sends a re-review to the API: a
  repository whose "Review with" names a harness has no API path for reviews any more, first or later. A re-review
  whose prior run has open findings is one `RECONCILE` run; one with no open findings is a `REVIEW` run, as the API
  path skips reconcile then, so an empty reconcile is never charged. Replies (`FOLLOWUP`) moved to the harness in step 7.
- **The review worker prepares and finishes; the run worker runs.** On `ContextAssembled` the saga sends
  `PrepareHarnessReview` (the review's round, its kind, the prior run read once from the projection, and the
  reviewer's packed forge credential; with no credential the review is refused as `reviewer_credential_unavailable`
  with attention). `HarnessReviewWorker` reads the pull request (abandoning a head that moved), loads the assembled
  context and answers `HarnessReviewPrepared` with the run's inputs. `HarnessReviewLaunch` then checks the round,
  composes the prompt and dispatches the run with those inputs, reading the round and applying its decision under the
  review's `ReviewRoundLock`, so a forced re-run cannot land between the check and a refusal (review of PR #370,
  code-quality/M-1). A round that ended meanwhile, or an admission that answers `review_run_cancelled`, is dropped,
  never refused; the ended round is dropped before any refusal that reads the repository's configuration, and a
  repository switched off its harness is refused as `review_harness_removed`. The run's answer is sent back to the worker as `FinishHarnessReview`, which parses it with
  `FindingsParser` and `VerdictsParser` (one JSON object carries `summary`, `findings` and `verdicts`) and answers
  `HarnessReviewGenerated`. The API path and the harness path share `ReconcileSteps`: the compare, the rename remap,
  the thread transcripts, the verdict backstop that downgrades a finding the change never touched, and the
  anchor-collision filter.
- **The inputs are read-only files at `/inputs`.** `context.md` holds the pull request's title and description, the
  linked issues, documents and rules, and the definitions of the symbols the change touches; a re-review adds
  `prior-findings.md`, the prior open findings numbered from 1 with their threads and the `git diff <prior head> HEAD`
  the agent runs itself (no diff is carried, ADR-011). Each file is fenced as untrusted data and cut at its cap with a
  marker (128 KiB and 96 KiB; the contract caps the set at 224 KiB). The files ride `ExecuteReviewRun.inputs`; the
  Docker runtime copies them as a tar (`0444`, owned by root) into the created init container, whose mount of the
  `inputs` volume is the only writable one. The agent mounts it read-only, the publisher not at all, and `RunUnitSpec`
  refuses any other wiring. They never travel as an environment variable. First reviews get `context.md` too, so a
  harness review now sees the linked issues that step 5's agent never saw.
- **The numbering is stored.** The prepare remaps the prior findings through the compare's renames, numbers them and
  stores that list in `comment_idempotency` under `harness:prepare#<round>` before rendering it; a redelivered prepare
  reads it back. The finish judges the answer's verdict ids against that stored list, never a recomputed one (a
  `/finding` filed mid-run would shift positions), and fetches the compare again only for the backstop. With no stored
  numbering no verdict is read. The finish stores its outcome under `harness:finish#<round>` before it emits, so a
  redelivered finish re-emits the first outcome. `PostComments`' recovery skips every `harness:` claim.
- **Both system texts.** A re-review's prompt is the REVIEW system text, then the RECONCILE system text, the step 5
  preamble with two more rules (judge every prior finding by its number; never report one again as new), the locked
  review suffix, and a third member of the answer object, one verdict per prior finding. The agent still gives no
  review verdict.
- **The outcome is applied on the review's ordered consumer, under the round lock.** `HarnessReviewGenerated` arrives
  on `cs.results`, keyed by review, with the review's other worker results; `HarnessReviewResults.acceptGenerated`
  checks the round under `ReviewRoundLock` and hands `ResultSaga.acceptHarnessOutcome` a `ReviewGenerated` with no
  `reconcileUsage`, so the saga charges nothing. A run failure still takes step 5's path, applied from
  `cs.run-results`.
- **Failures.** A prepare failure is a `HarnessReviewFailed` with the worker's retry classification. A finish failure
  the worker classifies as transient (an `IllegalStateException` caused by an `SQLException` among them) propagates, so
  `FinishHarnessReview` dead-letters with its paid answer and a replay finishes it at no cost; a permanent one fails
  the review terminally (`harness-finish`), since a retry would meet the same run id and never be answered. The
  failure names its round, and `HarnessReviewResults.acceptFailed` applies it as a `ReviewFailed` (retry schedule
  included) under the round lock only when that round is current, and then only for the current commit: a plain
  `ReviewFailed` skipped both, so a late round-1 failure, or its replayed dead letter, failed round 2 on the same head
  or scheduled a retry for it (review of PR #370, code-quality/H-1). A round that cannot be read is thrown for a
  replay, as a finished answer's is.
- **Charged once, as `RECONCILE`.** `ReviewRunCharges` charges the run under the review's call slot with the run's
  kind, so a harness re-review records one `RECONCILE` call and no `REVIEW` call for its round, where the API path
  records both. Anything that counts reviews by `ChargeKind.REVIEW` reads one fewer per harness re-review. Read on
  this branch, nothing does: `AnalyticsQueries` reads `review_finding` and `review_status`, never `llm_charge`; the
  spend caps (`SpendWindow`), the review list's cost and unpriced-call count, and the cost attention rows filter on
  `subject_kind`, never the call kind. Only the review page's cost card names the kind, so a harness re-review shows
  one "Reconcile" call.

**Step 7: replies on a harness** ([step 7 plan](superpowers/plans/2026-11-03-harness-reviews-7-replies.md),
"Changes after the plan check" included).
- **Every reply a harness repository answers runs on it.** `ConversationSaga` keeps every policy check (allowlist,
  ownership or mention, level, turn cap, "smart 1:1" in the worker). After them `HarnessReplyStart` decides where the
  answer comes from, before the API credential and the spend gate: a harness repository may have no API provider, and
  the run's funding applies the spend gate itself. An unreadable round or a missing reviewer credential refuses the
  reply, and so does a fork the unit cannot proxy (step 8); nothing falls back to the API.
- **The worker prepares and posts; the run worker answers.** `PrepareHarnessReply` makes the worker fetch the thread,
  apply "smart 1:1", claim the API path's own `followup:<commentId>` key, read the pull request's head and answer
  `HarnessReplyPrepared` with `thread.md` (the anchor, the review's other findings and the conversation, fenced, cut
  at 96 KiB). `HarnessReplyLaunch` composes the prompt (the repository's FOLLOWUP system text, a preamble that points
  at `/inputs/thread.md` and the diff command, and the locked follow-up contract) and dispatches one `FOLLOWUP` run.
  Its answer goes back to the worker as the post-only `PostHarnessReply`, which posts under the same claim and answers
  the existing `FollowUpGenerated` (with no usage) and `FollowUpPosted`, so the turn count, thread ownership and
  Bitbucket's thread-by-parent link work as for an API reply.
- **A turn is counted once per answer, and only for an answer that says so.** The harness worker resends
  `FollowUpPosted` until its events are known to have gone out, and a dead letter can be replayed after a later
  answer, so `review_thread_turn` (V110) keeps one receipt per answer, written in the statement that raises the count.
  An answer from before the receipts is a different problem: whether it was counted is named by nothing durable in
  every history, and its event can come back by any path in any order, so no migration can list them. The event
  carries the boundary instead: `FollowUpPosted.countsTurn` is true on everything emitted since, absent on
  everything before, and `ResultSaga` files an old answer without counting it. The policy errs toward one turn too
  few: an old answer never counted leaves its thread one answer before its cap, never one short. V113's per-thread
  id cutoff, which inferred the boundary from the greatest surviving answer id, was wrong when a higher id was
  counted before a lower one and is dropped by V114 (review of PR #371, code-quality/M-1).
- **One run per turn, charged once.** The run's call slot is the API reply's own, `CallRefs.followUpSlot(thread,
  comment)`, so `ReviewRunCharges` charges it under the identity `ResultSaga` charges an API reply under, and each
  turn is its own run and charge. The claim at prepare reserves the slot without blocking a redelivery, and the run id
  carries the head, so `HarnessReplyLaunch` first reads `factory_run` for a run of the same slot and sends none if
  one exists: a second prepare after a push would otherwise fund a second run whose charge the ledger then drops.
- **A reply answers a thread, not a round.** The run checks out the pull request's head the worker read, not the
  thread's anchor commit, which a force-push can make unreachable; the prompt tells the agent the code may have
  changed. A supersede never cancels a reply run and admission never refuses one for an ended round, as the API reply
  is answered after a push; a closed pull request cancels and refuses it. Its result is applied with no round check.
- **No silent ending.** A refused reply writes `FollowUpRefused` under the thread; a run that ends with nothing to post
  (failed, cancelled, over the cap, no reviewer account) writes `FollowUpFailed`; both clear the "responding" flag.
  The worker's quiet exits, on the API reply and at the harness reply's prepare (no thread support, a second human
  with no mention, a comment already answered), emit `FollowUpDeclined` (PR #457): the orchestrator files "reply not
  answered: <why>" under the thread (not for a comment already answered) and counts no turn. The flag is kept per
  reply: V122 adds `review_answering`, one row per reply being answered. The ask adds its row; a decline, a refusal,
  a failure or a posted answer (`FollowUpPosted` now carries its triggering comment) removes only its own, and the
  flag stays up while any row is left, in one transaction under the review row's lock. A turn-cap notice never set
  the flag and no longer clears it. A new run, an archive, a close and a `FollowUpPosted` from before the field clear
  them all (a trigger drops the rows). Removing the row is how a decline is consumed: only the decline that removed
  its reply's row files the line, so a redelivered decline, or one after the answer, the close or a newer ask, files
  nothing. Every ending that changed a row, the flag or the history broadcasts the review, also while another reply
  keeps the flag up, and so does a cap notice. The line is inserted in the transaction that removes the row, so a
  failed insert leaves the reply outstanding for the redelivery, and the broadcast follows the commit. The reply, its
  answer and its decline carry the reply's comment id (V122, `review_event.comment_id`), and the dashboard ends each
  reply only with its own ending. Limits that remain, not live-proven (docs/UNVERIFIED.md): a harness reply's refusal
  or failure still files its line on every delivery. The broadcast is a best-effort push, with two delivery limits:
  it reaches only the dashboards connected to the orchestrator instance that committed the ending (another replica
  is not told), and a crash between the commit and the push loses that frame. Neither loses data, but recovery is
  narrower than a reconnect: a reconnecting socket replaces only the live review summaries, and an open review detail
  page re-reads its history only when the summary's updated_at changes, which the lost push would have done. That page
  shows the committed state on its next REST read (opening or reloading it) or on a later update that changes
  updated_at. docs/UNVERIFIED.md, entry A declined reply clears "responding", names what the tests prove.
- **The answer mentions the person it answers.** On the live proof the bot named the author as plain text, which
  notifies nobody, because the reply prompt forbids hand-written mentions (the syntax differs per forge, and a wrong
  one fails to link or notifies the wrong account). Code Spire now opens every reply, API and harness, with the
  forge's own mention of the triggering comment's author: `CommentSink.mention` gives `@login` on GitHub and GitLab
  and `@{account_id}` on Bitbucket Cloud, or nothing when the author lacks that identity. `AnswerFollowUp` and
  `PrepareHarnessReply` carry `replyAuthor` (never the email); the harness prepare stores the mention under
  `harness:mention:<commentId>` for the post, since the run's result names only the thread and the turn. The FOLLOWUP
  persona now says the mention is added and the model must not name or mention anyone; a repository's customized
  FOLLOWUP prompt keeps its own text.
- **No attention row for a reply.** A refused reply is said in its thread's history, as a reply the spend cap refuses
  is; `REVIEW_HARNESS_REFUSED` speaks of a review that was not reviewed, which is false here.

**Step 3: the agent holds a placeholder, a model proxy adds the credential**
([step 3 plan](superpowers/plans/2026-11-08-harness-reviews-3-credential-proxy.md), "Changes after the plan check"
included). Built after steps 4 to 7, before fork pull requests (step 8).
- **Which units.** `spire.run.credential-proxy.mode`: `OFF`, `REVIEWS` (the default, review-lane units) or `ALL`.
  With egress `off` nothing is proxied. A harness opts in by declaring a `CredentialRoute`
  (`HarnessAdapter.credentialRoute`: upstream, injection kind, exact paths, path prefixes); one that declares none
  runs as before, with the real credential. Codex declares `https://api.openai.com` with a bearer key and the exact
  paths `/v1/responses` and `/v1/models`, or `https://chatgpt.com` with the seat's access token and account id
  and the prefixes `/backend-api/codex/` and `/backend-api/wham/`.
- **The adapter never sees the secret.** The run worker asks the adapter for its route with placeholder values, and a
  proxied invocation (`HarnessInvocation.credentialProxied`) is built from placeholders only. Codex then points a
  custom provider at `http://spire-model:8080` and, on a seat, writes a generated placeholder `auth.json`. The
  model proxy gets the API key, or only a seat's access token and account id, never its `id_token`.
- **Two internal networks.** The agent's network holds the agent and the model proxy; a second holds the model proxy
  and the egress proxy. The agent has no proxy variables and no route to the egress proxy, which for a proxied unit
  always enforces the harness's hosts. The model proxy is a small JDK-only process (`spire-model-proxy`, FSL-1.1-ALv2 as a
  deployable) in a container sandboxed like the egress proxy's.
- **The model proxy's log is the evidence.** One line per request, method, path and status only. A failed run whose
  model proxy saw a 401 on a model call path fails as `CREDENTIAL_REJECTED`, the first producer of that cause, and
  marks the pool member (`CredentialRefusalHasNoProducerTest` is deleted). Codex's own exit 120, a failed login
  step, stays `HARNESS_EXIT_NONZERO`; the spec's earlier claim that it maps to `CREDENTIAL_REJECTED` is corrected. A 403 is not a rejection: it can be a
  challenge or an entitlement answer, and marking would retire a healthy seat; the run keeps the adapter's cause. A
  refused path fails the run as `BLOCKED_EGRESS`.
- **A missing image stops only the proxied lane.** The worker logs it at startup and fails each proxied run as
  `IMAGE_UNAVAILABLE`, naming `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`; factory builds under `REVIEWS` are untouched.
- **Rejected:** handing the adapter the real secret and trusting it to place only a placeholder (the plan check's
  finding 9: the adapter is never handed it); counting a 403 as rejected (above).

**Step 3b: Claude Code reviews on an API key** ([3b plan](superpowers/plans/2026-11-11-harness-reviews-3b-claude-code.md),
PR #404; live proof 2026-11-12 in docs/factory/HARNESS-REVIEWS-3B-ACCEPTANCE.md).
- **A second harness, reviews only.** `spire-harness-claude-code` drives Claude Code (`claude -p`, stream JSON) for
  review runs only. Builds, fixes, item preparation, build defaults and manual dispatch on Claude Code are refused
  `harness_reviews_only` (`HarnessPolicy.allowsBuilds`), and work-item refusals name it. The image is opt-in:
  `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE` defaults to `none`, which every reader drops
  (`FactoryConfig.configuredAgentImages()`).
- **Proxied only.** Claude Code declares the route `https://api.anthropic.com`, `x-api-key`, exact path
  `/v1/messages`. The adapter refuses an unproxied invocation (`credential_proxy_required`), one that loads the
  repository's guidance and one that holds a sign-in, before a container exists, so the real Anthropic key never
  reaches a Claude Code agent.
- **The reviewed branch cannot steer it.** Every run carries `--bare --safe-mode --strict-mcp-config
  --disable-slash-commands --setting-sources user`, the most restrictive set measured (Claude Code 2.1.319) that
  still reviewed. Without them a positive control loaded `CLAUDE.md`, rules, skills, agents, commands, hooks, an
  `apiKeyHelper` and an MCP server from the branch, and a `settings.local.json` `env` entry sent the agent past the
  model proxy.
- **A thinking level is passed as `--effort`** (amended 2026-12-14; until then every level was refused, because nobody had
  measured that the pinned CLI takes one). Claude Code 2.1.319 sent each level it was given as `output_config.effort`.
  The CLI only warns about a word it does not know and runs at its default, so the adapter refuses one.
- **The key is chosen by its kind.** `harness_credential.type` now picks the key: a Claude Code run is funded only
  by an `anthropic` key, a Codex run only by an `openai` one (`HarnessPolicy.keyKind`), at all three dispatch paths,
  and pool health and attention are read per kind. Before 3b any `API_KEY` row could fund any harness.
- **An error result fails the run.** Claude Code reported an error with `"subtype":"success"`, `"is_error":true`; the
  adapter decides on `is_error`, the run fails `PROVIDER_ERROR` through the real fold, and its usage is still
  charged. Anthropic reports no reasoning count, so Claude Code reports `INPUT`, `CACHED_INPUT`, `CACHE_WRITE` and
  `OUTPUT`.
- **A Claude subscription is never a path.** It is refused `subscription_not_allowed` at every door: the review
  setting, build defaults, item preparation, sign-in start, sign-in completion for an older pending row,
  `addSubscription`, and a stored row from before 3b at `fund`. A refusal, never a silent swap to an API key. The
  dashboard never offers it. The branch is kept in code for history only:

  > NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
  > through a Claude subscription or to hold claude.ai tokens:
  > https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

- **Rejected:** a Claude OAuth injection kind on the model proxy, `CLAUDE_CODE_OAUTH_TOKEN` or a `claude setup-token`
  step (the terms above); Claude Code builds in this PR (deferred: only the read-only review shape was measured); letting the agent
  load project memory (a review's working directory is the change under review).

**Step 8: fork pull requests** ([step 8 plan](superpowers/plans/2026-11-13-harness-reviews-8-forks.md), PR #419; live-proven
in [HARNESS-REVIEWS-8-ACCEPTANCE.md](factory/HARNESS-REVIEWS-8-ACCEPTANCE.md)).
- **Untrusted, not "fork".** A pull request is untrusted when `from_fork` is true, NULL or has no row
  (`PushTarget.isUntrusted()`, derived in one place). Unknown is untrusted. A deleted fork reads as `false` at ingress
  and stays a trusted command; its head is on no branch and init fails it as before.
- **A command of its own.** An untrusted review is sent as `ExecuteUntrustedReviewRun`, with its own wire
  discriminator, carrying the pull request's ref (`refs/pull/<n>/head` on GitHub, `refs/merge-requests/<iid>/head` on
  GitLab, `PullRefs`). A run worker from before this step cannot deserialize it and drops it, so it never runs an
  untrusted review as a trusted one. The ref comes from Code Spire, never from the reviewed repository, and the fork's
  branch name never reaches the unit: init clones onto the fixed local branch `spire/review-<prId>`.
- **Init fetches the pull ref.** The run worker hands it to init as `SPIRE_FETCH_REF` and init
  (`CloneMain` → `WorkspaceClone`, inputs grouped in `CloneRequest`) fetches it after the clone with object checking
  on. The forge may lag behind the webhook, so a missing head is refetched: 3 attempts, 2 s apart, and any transport
  error counts as an attempt (a missing ref cannot be told from an unreachable host by type). Then it fails
  `CLONE_FAILED` naming the commit and the ref. An old `spire-publisher` ignores the variable, so every fork then
  fails `CLONE_FAILED` (docs/HISTORY.md, Upgrading).
- **Proxied only.** Before it asks the harness, the run worker refuses an untrusted unit when the mode or the egress
  would not proxy reviews, and again after the build when the unit has no model proxy (an arm with no route). The
  refusal is `BAD_COMMAND` with the detail `fork_requires_credential_proxy`, before any container starts, for Codex and
  Claude Code alike. Without it Codex would have run the fork's code beside the real credential, as it does for a
  trusted unit with no route.
- **The refusal is named.** The orchestrator maps that detail to `Refused` with the reason, so a review gets
  `REVIEW_HARNESS_REFUSED` and its attention row, and a reply gets `FollowUpRefused`. Bitbucket Cloud and Data Center
  have no ref this step uses (Data Center's `refs/pull-requests/<n>/from` is deliberately not), so an untrusted pull
  request there is refused `fork_pull_request_has_no_pull_ref`. The old `fork_pull_request_not_reviewed_on_harness`
  is gone. `/fix` on a fork stays refused (`FixTargets.whyNotPushable`).
- **A manual registration no longer asserts provenance.** The dashboard's register dialog wrote `from_fork=false`,
  overwriting a fork's recorded `true`; it now writes nothing, so a new row stays NULL (untrusted) and a webhook's
  value is never replaced.
- **An untrusted pull request gathers no linked context**, on the API and the harness path alike. A fork author
  writes the title and description the links are read from, so would choose which private issues and documents are
  loaded. The review's event log says `context links skipped: untrusted pull request`. Operator ruling 2026-11-13.
  Amended by 8b below: links from trusted people are gathered again.
- **8b (amended 2026-11-14): links from trusted people.** Operator decisions 2026-11-13 and 2026-11-14
  ([design](superpowers/specs/2026-11-14-fork-trusted-links-design.md)). On an untrusted pull request a link is
  gathered only from text written by a person with push access: a comment on the pull request by such a person, and
  the title, branch and description when the pull request's author has it. "Push access" is the `/fix` rule
  (`FixAuthorization.decide`: the person's ALLOW/DENY override on the repository, then the forge's effective
  permission through `FixPermissionService`); UNKNOWN, a failed read and a missing id do not count. The reviewer bot's
  comments never count, matched on its stable id (its handle can only exclude), and while the reviewer's identity is
  unknown nobody counts. Same-repository pull requests are unchanged. Shape:
  - The orchestrator marks `FetchDiff.untrustedPullRequest` (from the event's provenance on a webhook, from the review
    row on a re-run or a due retry), so only an untrusted pull request's worker calls the new port method
    `DiffSource.fetchPullRequestComments` (GitHub: conversation and inline comments; GitLab: non-system notes; page
    caps; the default reads nothing, so Bitbucket, refused upstream, reads nothing). A same-repository pull request
    costs no extra call. Rejected: a fork flag on the provider-neutral `PullRequest` (a second fork rule beside the
    ingress one), and reading comments on every pull request.
  - The worker sends `DiffFetched.linkSources`: per source, the author's stable id, handle and the links found (at
    most 50 links per source, 100 sources). Comment text is never sent or stored. A failed comment read keeps the
    pull request's own source and the review.
  - `ContextLinks` (now a bean) decides in the orchestrator, so the API and harness paths share it: one permission read
    per distinct author per review, side by side, at most 10 authors (the rest `AUTHOR_LIMIT`), because each read is
    bounded at 20 s and the results consumer is ordered. It gathers the union of the trusted sources' links and writes
    `ContextLinksTrusted` (link count, the authors who counted) or `ContextLinksSkipped` (the authors who did not, each
    with its reason). A message without link sources, from a worker before 8b, gathers none, as step 8 did.
  - Accepted limit: the first review usually starts before anyone comments, so a trusted comment helps the next
    re-review or a Re-run. Bitbucket forks stay refused. Not yet live-tested.
- **Rejected:** cloning the fork's branch (it needs the fork's URL, a credential for it, and its name in the unit);
  running a fork with the real credential in the agent behind the egress proxy only; Data Center's `from` ref in this step.

**Amended 2026-12-11 — the delta on a harness (PR #535, round-aware re-review slice 2).** The prepare reports the last
posted head as `HarnessReviewPrepared.deltaFrom` when the forge confirms it is an ancestor; the launch reads the round
and from round 2 writes a preamble whose diff command starts there, with the merge-base command as the fallback. From
the round threshold the severity sentence follows the lenses, and rule 6 of a re-review judges each finding as
written. Agent-entry runs keep the merge-base command.

---

## ADR-049 — Specification and plan are read-only harness runs; steps build on one chain

**Status:** implemented on `feat/m4-spec-plan` (PR #287), 2026-10-26. Accepted on its live proof on `spire-test`,
2026-10-26 to 2026-10-27: four one-line tickets became specifications and plans, built step by step on one chain
with each step verified, and #75 met M4's exit criterion ([specification, plan and steps acceptance record](factory/M4-SPEC-PLAN-ACCEPTANCE.md)).
PR #287 merged to master on 2026-10-27. Supersedes the mechanism sentence of FR-F18
(`docs/factory/PRD.md`) and of AUTONOMY §1, which said spec and plan were "one model call, no sandbox".

**Context.** M3.5 copies the ticket into a specification and writes a fixed one-step plan, so a vague ticket
reaches the agent as vague as it was written, and work bigger than one prompt is attempted in one run. The
design is [the M4 specification, plan and steps specification](superpowers/specs/2026-10-25-factory-m4-spec-plan-steps-design.md);
its section 9 holds the review amendments (A1..A22) and the
[plan](superpowers/plans/2026-10-25-factory-m4-spec-plan-steps.md) the builder's decisions.

**Decision.**
- **A repository chooses.** `repository_build_defaults.preparation` is `composed` (the default, M3.5's copy) or
  `generated`. A switch applies only to items admitted after it: admission records the draft on the item, and
  the copy sweep skips any item admitted as generated.
- **Specification and plan are runs, not model calls.** Each is a short read-only harness run on the
  repository's build harness, model, effort and payment (`RunCommand.ExecuteWorkDraftRun`, kinds `SPEC` and
  `PLAN`): it can read the repository, which a plan of vertical slices needs, and a subscription seat pays
  nothing extra. The publisher runs in `READ_ONLY` mode with no write credential; a repository change is
  discarded and reported as a warning. The orchestrator still calls no model.
- **The artifacts travel through the image contract.** The agent writes `$SPIRE_ARTIFACT` (the specification
  Markdown, or the plan JSON) and, on a build, `$SPIRE_STEP_SUMMARY`; the entrypoint copies them to the
  handoff, the publisher reads them as regular files only and caps them, and the run worker scrubs the run's
  secrets before sending (AGENT-IMAGE-CONTRACT.md).
- **A draft until both are approved.** `WorkDraft` on the item holds stored references, revision counts and
  approvals; the text is stored encrypted and posted to the ticket through a `draft` outbox effect. A spec or
  plan gate under `approve` is a result gate on the artifact's digest; the dashboard alone may Revise with a
  note (three per phase and generation). Both approved, the system registers a `WorkPreparation` under binding
  6, refused `draft_setup_changed` when the build setup changed since the plan was written.
- **Steps build on one chain of held checkpoints.** Binding 6 accepts a plan of 1..`maxStepsPerPlan` steps, and no more
  than the cursor's 50 or the build runs the item has left, since each step builds in at least one run. The
  plan cursor (`WorkSteps`) lives in the decider: step k+1 starts from the newest step run that holds a bundle
  and must descend from its head; a lost checkpoint fails the step into the verify gate and never falls back to
  the base. Each step verifies; a step that commits nothing completes as empty; deliver publishes the last
  non-empty step's head as one pull request, and every step empty waits at `plan_produced_no_change`. No
  permission gate opens between steps (`EntryMode.STEP`); the final land approval remains the human check.
  That is the author's call.
- **Every step's summary is carried forward.** Decisions, rejected alternatives and deviations are stored
  encrypted per step (`work_step_summary`) and quoted into every later step's prompt as data, within a 48 KiB
  prompt budget that the plan is checked against when it is accepted.
- **Readmit reuses, Regenerate rewrites.** Readmit keeps an approved draft and its registered preparation and
  rewinds the cursor, so a new generation spends nothing on spec and plan; a draft nothing was registered from
  is written again. Regenerate clears both, and is refused wherever readmit is refused.
- **`kind` and `step_index` answer #115's phase column.** `factory_run.kind` already names spec, plan, build and
  fix; `step_index` names the step. No `phase` column: verify is not a run.

**Consequences.**
- Under profiles where spec and plan are `auto`, a generated repository spends two runs, plus up to one
  automatic retry each, before the plan gate. The setting's copy says so.
- Spec and plan runs are charged under the Build capability (ADR-035) with charge kinds `SPEC` and `PLAN`; they
  count toward wall-clock, cost and calls, not `maxRunsPerItem`.
- The publisher's stdout reaches the run-worker host's Docker log, so "never logged" holds for our services
  only; the text is scrubbed before it leaves the run worker (docs/UNVERIFIED.md).
- A ticket edited after its specification was approved changes nothing until Regenerate.

**Rejected.**
- **A model client in the orchestrator.** It could not read the repository, and would add a second payment
  path beside the build's.
- **A specification or plan file in the repository.** A second source of truth, and a diff the reviewer must
  review (FR-F18).
- **One pull request per step, or a gate between passing steps.** The operator rejected per-step approvals
  during the land design; one pull request is what review and land already handle.
- **Falling back to the base when a step's checkpoint is lost.** It would silently discard completed steps.

---

## ADR-048 — Land merges through a durable effect pinned to the approved head

**Status:** implemented on `feat/m4-land` (PR #243), 2026-10-22. Accepted on its live proof on `spire-test`,
2026-10-23 to 2026-10-25: two clean merges under each ticket rule, a conflict fixed by a land fix, a merge by
hand and a protection block handed over ([land acceptance record](factory/LAND-ACCEPTANCE.md)). PR #243 merged
to master on 2026-10-25.

**Context.** Approving land recorded the answer and merged nothing: the item ended at `land /
capability_unavailable`, and the screen then offered Readmit, which would build and propose the same work
again (#43, [M4 verify acceptance](factory/M4-VERIFY-ACCEPTANCE.md)). The design is
[the M4 land specification](superpowers/specs/2026-10-21-factory-m4-land-design.md); its section 6 holds the
operator's decisions and section 10 the review amendments.

**Decision.**
- **A durable effect, pinned to the approved head.** Entering land with an approved gate writes one
  `work_land_effect` row in the same transaction, with `approved_head` = the gate's artifact. `WorkLandSweep`
  reads the pull request through `PullRequestLander`, waits for checks, and merges with GitHub's `sha` pin, so
  nothing but the approved head is ever merged. GitHub only: a forge with no lander keeps `land /
  capability_unavailable`, and `auto_if_green` stays unwired.
- **An uncertain merge is read, never re-sent.** The row is committed `uncertain` before the merge call. A row
  found there only reads the pull request: merged is recorded; open at the approved head goes back to
  checking; anything else is handed over. A 5xx or an I/O failure is uncertain; every status below 500 is
  definite (the ADR-043 rule, applied to a merge). A human takeover refuses only rows before the merge call;
  an uncertain row on a taken-over item keeps reading for six hours, because GitHub can still finish the merge.
- **Approval is re-observed before the merge.** Under the item lock, before the merge is claimed, land re-reads
  the ticket's labels, the policy revision and the source, as delivery does before its permit. A change since
  approval, or land no longer `approve`, hands the item over (`land_policy_changed`); a ticket that cannot be
  read holds the merge (`land_read_failed`). Stop land ends a land that has sent no merge and refuses its row
  in the same transaction.
- **One reading decides** (`WorkLandDecision`, pure). A moved head is handed over (`land_head_moved`). Checks
  are reduced from the check-run and status lists, never GitHub's combined state, and an empty set passes. A
  failed check, a conflict (`dirty`) or a branch behind its base is the code's. Cancelled, timed-out or stale
  checks, branch protection, a draft, and a merge method the repository does not allow (read from
  `allow_*_merge` before any merge call) are not, and are handed over with GitHub's message.
- **A refusal caused by code loops.** `LAND_FIX_REQUESTED` rewinds the item to build on the same pull request.
  The fix run clones the item branch at the approved head, merges the base for a conflict or a branch behind,
  and may push to the item branch only while it still points at the approved head
  (`WorkPublicationPermit.expectedRemoteHead`). Verify runs; the build and deliver gates are skipped (the
  operator's decision: the next land approval is the human check); the reviewer reviews the push; a new land
  gate opens on the new head. A failed check or a conflict spends one of the repository's fix attempts
  (default 3); a branch behind does not. Spent attempts, a limit of the item (its repairs, time, cost or calls), a review with open blockers,
  and a failed or stopped fix run hand the item over.
- **Handed over means the operator.** `LAND_HANDED` leaves the item at `land / awaiting_input / <reason>` with
  no gate. The operator retries land, which opens a fresh gate on the verified and reviewed head and is
  refused when the pull request moved, or stops it. Both need a verified operator and a note. An approval
  resolved before a hand-off is never reused. Stop also ends an item at `land / capability_unavailable` or
  `land / not_eligible`, which nothing else moves on.
- **The merge completes the item.** `WORK_ITEM_LANDED` records the pull request, merge commit, method, merger
  (`factory`, or the stable provider id GitHub names in `merged_by`) and time, and the item is `completed /
  landed`. The method is the one the factory sent, kept on the row when the merge is claimed; a merge the
  factory did not make records `unknown`, because GitHub's pull request read does not report it. The branch delete (only while the ref still reads the merged head, three tries) and the ticket
  follow it and never hold completion.
- **A person's merge or close is a fact, not a takeover.** GitHub's `pull_request closed` becomes activity
  `merged` or `closed`. A person's merge lands the item with that person as merger, also during a land fix,
  whose run is held and whose late result is accounted; a close stops the item (`pr_closed_by_human`). The
  factory's own merge webhook, and its own pushes from a recorded or current bot identity, are left to the
  effect. `WORK_ITEM_LANDED` is recorded at most once per generation and pull request.
- **The ticket is told, not closed, by default.** Per repository, `comment` (the default) posts that the work
  is merged and keeps the ticket's status, because testing follows the merge; `close` comments, then closes on
  GitHub Issues and GitLab. A Jira source under `close` keeps its status and the item notes
  `ticket_close_unsupported`. These `post_land` outbox rows drain whatever the item's phase.
- **No readmit after land.** A landed item refuses readmission with `readmission_landed`. An item waiting at
  land (handed over, land unavailable, or land off), or inside a land fix, with its pull request open refuses
  with `readmission_land_pending`.

**Consequences.**
- The merge method, ticket rule and fix attempts (`repository_land_settings`) are facts about the repository,
  not policy: no label can choose them. No row means merge, comment, 3.
- The branch delete is check-then-act. GitHub's ref delete takes no expected sha, so a push landing between
  the read and the delete goes with the branch (`docs/UNVERIFIED.md` §E). Nothing relies on the delete to stop
  a late push; the sha-pinned merge is the guard.
- A person's merge with no webhook is noticed only when a land row reads the pull request.
- Where land cannot merge (GitLab, Bitbucket, no FACTORY account, `auto_if_green`) or is off, an item that
  reaches land waits there, and Stop land is its only way on. A readmit after that Stop builds the work
  again beside the delivered pull request, which is still open (`docs/UNVERIFIED.md`, M4 land).
- The recorded method is an observation only for the factory's own merge; a person's merge records `unknown`.
- Each fix is a build run: the seat or key pricing and the spend checks apply to it. Since 2026-12-26 it counts as a repair of the item
  and not on `maxRunsPerItem`, but a maximum of 0 still stops it (ADR-045).

**Rejected.**
- **GitHub's update-branch API for a branch behind its base.** Its merge commit would reach a land gate
  unverified.
- **Re-sending a merge whose answer was lost.** A merge is sent again only after a read proved the pull request
  still open at the approved head.
- **Closing the ticket by default.** A merged pull request is not finished work; testing follows it.
- **Merge queues.** A repository that requires one is handed over (`land_blocked`), not driven.

**Amended 2026-12-24 (artyomsv/code-spire#655): the approval covers the open threads it lists.** A finding that does not block left its thread
open, and a branch that requires every thread resolved then held an approved land without a named cause.

- When a land gate opens, the reviewer's own open threads whose findings `BlockingRule` does not count are written on the gate and shown in the
  decision. The approval copies the list, so a later review can never add a thread to it. A review that cannot be read as a whole, or a
  rule that cannot be determined, gives no list, and nothing is resolved. The list is encrypted, because it names open findings.
- **Only an approval in the dashboard covers the threads,** because only the dashboard shows them. One from the ticket or from a pull request
  review lands the pull request and resolves none.
- After the approval, while it still stands, the REVIEWER account replies on each thread with the reason and resolves it. Then the merge goes
  on. A thread stays open when a person opened it, when a person spoke after the bot, when its finding blocks by now, or when any of this cannot
  be read.
- **It must be the REVIEWER account.** The next review reads a thread that somebody else with push access resolved as a decline of the finding, and the
  factory account has that access. The bot's own resolve never is a decline. No review row changes, so the finding stays open or deferred.
- One pass at a time writes on the threads, under a claim that ends after two minutes, and it asks for that claim again before each write.
  Stop land takes it away, and so does a change of the source or the policy. The ticket's labels are read once for each pass.
  A write that is already on its way is not recalled.
- A land's own reply never counts as the bot's last word, whichever attempt wrote it, so it hides no person who spoke before it. The bot
  resolves a thread only after it saw its reply there.
- Each thread stands alone: one that GitHub refuses to resolve stays open, and the others and the merge go on. A thread that a land resolved is
  not listed again by the item's next land gate.
- A fault while answering holds the merge back for 10 minutes at most, counted from the first such fault. GitHub's own rule decides after that.
- A blocked merge, one whose checks took too long included, is handed over with each rule found (threads with links, requested changes, a missing approval, a code owner, a required
  check) and each rule that could not be read. `required` is false when GitHub did not say that the branch demands it. An unread rule is
  never taken for a met one, and with no known cause the screen says so. A code owner is always a possible cause only: another owner of the
  same files can have approved, and GitHub's list of requests does not show it.

**Rejected.** Resolving the threads when the review is posted, because nobody has agreed to it then. Resolving every open thread, because a person's
question would disappear.

**Amended 2026-12-26 (artyomsv/code-spire#754; live-tried in part;
[design](superpowers/specs/2026-12-26-retry-stuck-items-design.md)): an automatic try after a land fix always ends at a new gate.**
A land fix whose run failed, or whose push did not succeed, no longer waits for Retry land alone.
- When the pull request conflicts with a base commit that nobody merged into this head, one repair starts by itself. It is a review fix, so its push is reviewed
  and then a new land gate opens. It needs a fix attempt that is left. When it fails, the item waits at review, not at land.
- When nothing blocks the merge any more, a new land gate opens by itself, as Retry land opens it.
- **Nothing is merged without a new approval,** and no earlier approval is used again.
- A land that was handed over without a fix (`land_blocked` and the others) still waits for Retry land. So does a fix that a person stopped.
- **A gate that opened by itself can expire,** and the item then stops, as at every gate. An item that is handed over does not expire. This price was accepted, because it saves the person a step.
- Retry land is refused for a pull request that is closed or merged. Before, it opened an approval that could lead to nothing.

---

## ADR-047 — The reviewer posts a forge-native review where the forge has one

**Status:** implemented on `feat/github-reviews` (PR #196), 2026-10-15. Accepted on its live proof on
`spire-test`, 2026-10-16 to 2026-10-18: Approve, Request changes, Comment with the setting off, and a re-run
that dismissed the bot's own hold ([GitHub reviews acceptance record](factory/GITHUB-REVIEWS-ACCEPTANCE.md)).
The fallbacks are proven against fakes only (docs/UNVERIFIED.md).

**Context.** A summary issue comment left GitHub's sidebar at "No reviews": nobody could see from GitHub
that a PR was reviewed, or approved. The operator asked for real reviews during the M4 verify proof. The
design is [the GitHub reviews specification](superpowers/specs/2026-10-15-github-reviews-design.md).

**Decision.**
- **One review per run.** On GitHub the worker posts a pull request review: verdict, the summary as the
  body, every inline finding inside it. GitLab and Bitbucket keep the summary comment.
- **The orchestrator decides.** Request changes means at least one open BLOCKER, the same count the land
  gate waits on; degraded means Comment; otherwise Approve. The command carries the assessment, the verdict
  to post, and whether the repository lets the bot approve.
- **Reviewer may approve (per repository, default on).** Off: every review is a Comment with the verdict in
  words, and the worker dismisses the bot's own standing Request changes after posting, because a Comment
  review clears nothing on GitHub. A reviewer registration without a bot identity never gets an Approve:
  the land gate's guard is the recorded machine actor, and a blank one would let the bot's Approve through.
- **The fallback ladder.** GitHub refuses a verdict on one's own PR: post again as Comment, once. GitHub
  rejects a review for one bad anchor: post the body, then the findings one by one, then update the body.
- **Idempotency.** The worker saves each part by review, head and run token before posting. It looks for
  the exact run and part on the forge before writing. Untagged commands also use the old anchor claims.
  *Amended 2026-12-24 (artyomsv/code-spire#727):* when the post is not confirmed (no answer, a server error, or an
  accepted post whose answer could not be used), the worker looks for the review by its run marker in the same
  command, up to 3 times, before it reports a failure. No look starts later than 60 seconds after the failure; the
  last one may end later. So a review saved on the last try can complete its round, if a look finds it. A look that
  fails is not "no review": the failure then says that the review may be on the pull request, and the next try looks
  before it posts. A review that the forge confirmed, but whose comments cannot be read, is kept
  (`CommentSink.ReviewThreadsUnread`); one whose comments are not all listed yet is looked at again in the same way. A
  confirmed part remains pending until all expected threads are known. The worker records the body-only
  fallback in the part before sending it. Only that fallback owes separate comments and a body update.
  A delayed comment never causes a second copy in the body. The post of a review
  may take 60 seconds (`CommentSink.REVIEW_POST_TIMEOUT`), and all pages of one look together 60
  (`REVIEW_READ_TIMEOUT`), redirects and bodies included; every single GitHub request keeps its limit of 10. `LlmTimeoutBudget` counts the posts, the
  paged reads and the looks.
- **The factory asks.** After a delivered PR is ready, the factory requests the reviewer bot once per
  attempt and PR, with a receipt; a refusal is a receipt, never a wait. *Amended 2026-12-27
  (artyomsv/code-spire#774): a refusal is shown as the reason of the wait and asked again after 10 minutes.*

**Consequences.**
- `review:<id>` is the summary thread ref on GitHub: a reply to it is a top-level PR comment, and reading
  it gives the body plus the comments after it.
- A reviewer account with read access can post reviews but cannot dismiss its own hold; the WARN names it.
- Branch protection rules decide whether the bot's Approve counts; this design does not read them.

**Amended 2026-11-14 — Block approval at (PR #420, V115;
[the approval threshold design](superpowers/specs/2026-11-14-approval-threshold-design.md)).** Live on `spire-test`
#106 the bot approved beside an open MAJOR finding, which the operator read as a contradiction. Each repository now
has a "Block approval at" level: `BLOCKER` (the default, and every repository that existed before), `MAJOR` (Major and
above) or `MINOR` (Minor and above); `INFO` and `NIT` never block. Request changes now means at least one open
finding at or above the repository's level; none means Approve, and a degraded review stays a Comment. "Reviewer may
approve" off still wins. The land gate counts at the same level, and the review page calls those findings blocking.
An unknown repository counts at `BLOCKER`. The `ReviewVerdictDecided` timeline line keeps `open_blockers=N` at
`BLOCKER` and names any other level (`open_at_or_above_major=N`, `no_open_at_or_above_minor`).

**Amended 2026-11-24 — Verdict labels (V120;
[the verdict labels design](superpowers/specs/2026-11-24-verdict-labels-design.md)).** On the first production review
(code-spire PR #443) the bot approved and the pull request kept its `review: requested` label, so it still said it
waited for a reviewer. Each repository now has "Verdict labels", off by default and offered on GitHub only. On, after
the review is posted the worker sets one label from the decided verdict (the assessment, not the posted event: an
approval posted as a Comment still labels `review: approved`; Request changes labels `review: changes-requested`),
removes every other label starting `review: `, keeps unrelated labels and creates a missing label. A degraded,
refused, failed or superseded review sets none. Labelling is best effort: a failure rides on `CommentsPosted` as
`labelFailure`, raises a `REVIEW_LABEL_FAILED` warning and never fails, retries or re-posts the review; the next
report clears it. The attempt runs once per review run: its outcome, success or failure, is recorded in the worker's
claim store under `LABEL`, and a redelivered PostComments reports that outcome without calling the forge, so it cannot
overwrite a label set since (review of PR #444, M-1). The claim store failing is best effort too (M-2): a claim that
cannot be read sets no label, and an outcome that cannot be recorded keeps the label; either is reported as the
label failure, and the posted review is still reported. A worker that dies between the call and the record, or whose
record cannot be written, labels again on redelivery. The port capability is `CommentSink.setVerdictLabel(repo, prId, VerdictLabel)`; GitLab and
Bitbucket keep the default, "unsupported".

**Amended 2026-12-20 — a required check that has not reported is waited for, and "Wait for" (V151,
artyomsv/code-spire#627).** A review of artyomsv/code-spire#622 started while seven jobs ran: the `master` ruleset
still required a job that had been split into shards, and a required check that has reported nothing is not in the
rollup, so a green subset released the wait. The wait now reads the target branch's requirements apart from the
rollup: the rules that apply to the branch (`GET /repos/{o}/{r}/rules/branches/{branch}`) and classic protection from
the branch read. A requirement no reported check meets (by name, and by app when the rule pins one; a commit status names no app, so
only GitHub's own `isRequired` lets it meet a pin) is counted pending, in the total only, and named, with its app
when two pins share a name. A lookup that fails or reads incomplete is the unreadable path; it never establishes that
nothing is required. A `workflows` rule is incomplete by nature (its jobs have no name before they report), so a branch
that requires a workflow is unreadable too, as is a rule with no type or a pin that is not a number. Each GitHub repository picks "Wait
for" under "After checks finish" (`repository.checks_scope`): **required checks** (the default, for existing and new
repositories): the checks GitHub marks required and those meeting a requirement, every check when nothing is
required; **all checks**: every check reported on the head plus every missing requirement. The first read, the next
ones and the re-read of a skipped head all read the setting as it is then, so one rule counts them. **Decision on
missing checks:** a required check that never reports holds the wait in both settings; at the 60-minute timeout the
review starts once, never approves, and its `ChecksTimedOut` line names the head, how many required checks never
reported and each one, and does not say the checks finished. The Reviews list names the set counted ("Required
checks" or "All checks", the fallback included) beside the numbers. A refused rollup query falls back to the REST read,
which reads the requirements the same way (`GitHubReviewFallback`). A save of the setting while a read is out is read
again in the new setting, and an outcome is claimed only while the repository still has the setting its read was
made in (checked in the claim's own statement). A commit status names no app: under two pins on its name, or on the
REST path under any pin, the read is unreadable. Not covered: a status GitHub evaluates on the test merge commit only; the wait reads the
head, so such a status holds the wait to the timeout.

**Amended 2026-12-13 — the review waits for required checks.** On GitHub, when GitHub marks any of the head's checks required for the
pull request (`isRequired` in its status rollup, which applies rulesets, app pins, required workflows and classic
protection itself), the wait counts only those; when it marks none, every check counts. A red check nobody
requires then no longer skips a review or sets `review: ci-failed`; when GitHub marks none required, a red one still does; a head skipped under the old rule is revived on its next read
when its required checks pass. A required check that has reported nothing is not in the rollup and is not waited for,
as before (superseded 2026-12-20, above). The land path still sees every check (amended 2026-12-13, after GitHub's own Semgrep code-scanning run
stayed `queued` for hours and held reviews to the timeout). The wait wakes on
`check_run` completed too: a suite completes only when all its runs do, so a required job beside a slower one of the
same workflow would otherwise wake nothing until the 5-minute sweep.

**Amended 2026-11-24 — Review waits for CI (V121;
[the CI-wait design](superpowers/specs/2026-11-24-review-waits-for-ci-design.md)).** A review a repository started on
the 60-minute check timeout ("Start review: after checks finish", checks still pending) is posted as a Comment
(reason `checks_unfinished`) and sets no `review: approved`, even with an approving assessment: an approval the bot
withheld because CI had not finished must not reach the label. A blocking assessment still labels
`review: changes-requested`. This exception is the CI hold's alone: a review held by "Reviewer may approve" off
still labels from its assessment as above. A review whose run cannot be identified while its verdict is decided is
treated the same way (`checks_unconfirmed`). Both are carried by the existing `verdictLabels` input of PostComments:
the orchestrator sends it off for such an approval, and the worker's label path is otherwise exactly the one above.

A head whose checks failed gets no review, no charge and **no label**: the dashboard shows it as "Skipped: checks
failed" with the failed checks' names, and its history line says the same. A `review: ci-failed` label was built
and removed before this shipped (operator decision, option A, 2026-11-25): a label a skipped run sets is not tied to
a posted review, so a late or replayed one can stand beside a newer run's verdict, and two designs that tried to
order or converge it (per-run receipts with an undo, then a desired label converged by every command) each left a
window or overwrote a person's label. It will come back as its own change with a simpler design.

**Amended 2026-11-27 — a red build sets `review: ci-failed`
([the CI wait design](superpowers/specs/2026-11-24-review-waits-for-ci-design.md), item 6).** It is back, with two
guards in place of ordering or converging labels. With "After checks finish" and Verdict labels on, the call that
ends the skipped run sends one `LabelChecksFailed` (a recovered skip sends none); the worker claims the run once
(`LABEL_CI_FAILED#<round>`, a redelivery reports the recorded outcome with no forge call) and reads the pull request's
head right before writing, writing nothing when it is no longer the skipped commit. The label is set through
`setVerdictLabel`, so other `review: ` labels go and a later review's verdict label replaces it. The outcome
(`ChecksFailedLabelled`) records a failure as `label_failure` for that run's `run_round` only, raising
`REVIEW_LABEL_FAILED`. The window accepted: a dashboard Re-run on the same commit while a ci-failed write is in
flight can land the label after the new verdict label (docs/UNVERIFIED.md).

**Amended 2026-12-10 — a green re-run of a skipped head reviews it
([the CI wait design](superpowers/specs/2026-11-24-review-waits-for-ci-design.md), item 6).** "Re-running CI to green
on the same commit starts nothing" is withdrawn: it left a review skipped for good after one flaky job (spired.dev,
PR 530, a CodeQL job that lost the Gradle plugin portal and passed on its re-run), and the only way out was a person's
dashboard Re-run. A skipped run is now read again by the `check_suite`/`status` webhook of its head and by the sweep
(every 15 minutes, for 24 hours after its wait began). A green read of an open pull request (the forge's state in the same
read) claims the skipped row `reviving` (V135), a recoverable intent the sweep finishes after a crash, and under the
review's round lock submits the command `ReviveReview{commit,round,CHECKS_FAILED}`. The aggregate appends
`ReviewRequested` with trigger `checks-passed` only while the run that ended last is that very skip (its
`ReviewCancelled` reason is folded as `cancelReason`, and the starting trigger as `runTrigger`), so an operator's Stop, a
close, a push or a Re-run admitted first is never revived or superseded. Under the same lock it checks every gate an
automatic review passes: not archived (archive takes the lock too), not Observe mode, the pull request open on the
review row, its stored author admitted by the selected reviewer's allowlist or the factory account. It clears only
the worker's claims slotted by that head (conversation receipts and the `review: ci-failed` receipt stay). The new
round follows the repository's Start review setting, fixed on the claim before the append (`revival_waits`): "After
checks finish" waits for its checks, "Immediately" starts at once, sent under the lock only while that round is current.
Recovery after a crash uses that fixed mode and takes only a round whose trigger is `checks-passed`. A verdict label
replaces `review: ci-failed` if the new round sets one; a Comment assessment sets none, and the old label stays. A late skip event writes `skipped` only over its own
round's header (`SkippedStatus`). Rejected: keeping a red wait open (the 60-minute timeout would start a
review on a red build), Spire re-running failed jobs itself (needs `actions:write` on the customer's CI, and a network
fault inside a job concludes `failure` like a code fault), and CI retries alone (fixes one repository only).


**Amended 2026-12-10 — only Major and above block from the round threshold (PR #531, V134;
[the round-aware re-review design](superpowers/specs/2026-12-10-round-aware-rereview-design.md)).** A repository's "Only
Major and above block from round" (0 = never, 2 to 6, default 3 for every repository) raises "Block approval at: Minor"
to Major from that round of a pull request's review. The round is one more than the reviews already posted
(`ReviewCompleted`). It applies to every open finding, whichever round raised it, and the verdict, the land gate and the
review page use the same raised level; a Blocker or Major level is never changed. The posted summary says so first (after a CI notice, when there is one),
and the timeline reason names the round and the repository's own level. An unreadable round keeps the repository's
level.

**Amended 2026-12-11 (round-aware re-review, slice 3).** A declined finding is closed and does not block: a person with
push access declined it (a reconcile `acknowledged` backed by their reply, a reply the bot withdrew, or the thread
resolved by them), recorded as `FindingDeclined`, never for a BLOCKER. The approval body lists every declined finding.
A decline in a reply posts no verdict by itself; the next push or Re-run does, and a same-head Re-run with nothing open
makes no model call.

**Amended 2026-12-12 (round-aware re-review, slice 4).** The round limit (app setting `review.round-limit`, default 8, 0
or 2 to 20): from it no new finding but a Blocker is posted, and only Major and above block. A round that held back a
new Major or above on the delta, with nothing tracked blocking, posts a Comment with reason `round_limit`, withholds
the approved label, marks the pull request (V138) and raises `REVIEW_ROUND_LIMIT` once; a factory land waits
(`review_round_limit`) while the limit held the delivered head. The hold lasts until a reset: every later round at the
limit posts the same Comment, so the bot stops and a person decides, by merging or by Re-run as full review. An open
Blocker still requests changes.

**Amended 2026-12-16 (the round limit posts Blockers and Majors).** The paragraph above is replaced. From the limit the
reviewer keeps reviewing every push: a new Blocker is posted anywhere, a new Major on a line changed since the last
reviewed head (every line when that change is unknown), and the other new findings are counted in the body and never
listed. Posted findings block at the repository's level, as in any round from the threshold: at Blocker (the default) a
posted Major does not block. Nothing is held: no `round_limit` Comment, no `REVIEW_ROUND_LIMIT` row, no land wait;
V144 clears the V138 hold columns. For one release (v0.2.18) a result from an older worker with `limitHeld` above 0
still posted a Comment with `round_limit`, and a factory land waited on that head; the release after it removed that
guard and V145 drops the columns. Why: on stukans/monorepo#2034 rounds 8 to 15 listed 33 findings under "**Verdict:**
approve", the author's agent fixed each list and pushed again, and the hold sent no label, so no person was asked
(docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md).

**Amended 2026-12-17 (the severity ladder, V146, V147; [design](superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md)).** This replaces the round limit. What a new
finding must be to be posted, and to block, gets stricter by round, per repository. Round 1 posts everything and blocks at
the repository's level. From "Only Major and above block from round" (default 2, was 3) a new finding is posted only when
it is a Blocker, or a Major on a changed line, and the level is at least Major. From "Only Blockers block from round"
(0 = never, 2 to 20, default 4) only a new Blocker is posted; a Major open from an earlier round still blocks, because the
level never rises above Major. A finding in a document (`DocumentPaths`) is posted in round 1 only and does not block;
the one exception is a SECURITY Blocker, and the worker lowers any other document Blocker to Major. "Documents can block
approval" (default off) treats documents as code. The verdict, the land gate and the review page all count with one
`BlockingRule`; with no readable round it is the rule from before, documents included. Findings not posted are counted in
the body, never listed, and stored for the review page (Minor and above, at most 50 a round). Why: stukans/monorepo#2056
took 18 rounds, approved once in round 6, and most of its later findings were on one Markdown runbook. The price: a real
Major that a late round finds is not posted.

**Amended 2026-12-12 (automatic restart, V139).** How often a skipped head is read again (15 minutes) and for how long
(24 hours) are now settings, with a switch (Settings → General, "Automatic restart"), shared with the restart of failed
reviews (ADR-016). Off, or unreadable, neither the sweep nor a check webhook revives a skipped head; a revival already
claimed is still finished.

**Amended 2026-12-26 (artyomsv/code-spire#754; live-tried in part;
[design](superpowers/specs/2026-12-26-retry-stuck-items-design.md)): one automatic try, and one round for each base commit.**
A review fix that failed handed its item to a person, and nothing looked at it again, also when the cause was gone. And Recheck refused a
conflict that appeared after a repair of checks, with the false reason that it was already tried.
- **One round for each base commit.** A round answers a conflict only when it merged this base commit. Without a conflict one round for each head stays the rule,
  and a round that a conflict replaced still counts, so a conflict that goes away buys no second repair of the same checks.
- **One automatic try.** The pull request watch continues a handed-over item when its pull request has a new conflict that matters, or when the review of its head
  passed. At most one repair starts by itself for each generation and head, whatever changes later. The mark `AUTOMATIC_RETRY` and what it starts are one
  transaction, so a restart or a second orchestrator starts nothing twice.
- **A change is a fact, not a time.** A base that moved without touching a file of the pull request is no change after a merge that failed. Without that test a busy
  repository would pay for each failed merge twice.
- **A person's decision stays.** A cancel, a Stop, a gate that was rejected or expired, a takeover, a draft and a push by a person are never undone. The item's limits stay too.
- **A finding that the fixer left stays with a person,** also with a new conflict: the merge would be a paid build that does not answer it.

**Rejected.** Putting the item back in review and letting the review sweep decide: a conflict beside a posted review could never start, and the item could wait there with no
button. A table with a due time, as for failed reviews: time changes nothing here, and it would be a second source beside the item's history (ADR-010). Pressing Recheck
by timer: it repeats the same failure until a limit stops it. The `push` webhook of the base branch: it needs one more event in the webhook, and the pull request must be read anyway.
---

## ADR-046 — Verify runs the operator's checks on a clean copy of the checkpoint

**Status:** implemented in M4 slice 1 (PR #184), 2026-10-07. Accepted on its live proof on `spire-test`,
2026-10-08: a passed, a failed-then-retried and an unverified build
([M4 verify acceptance record](factory/M4-VERIFY-ACCEPTANCE.md)).

**Context.** The three M3.5 builds stopped at `verify / capability_unavailable`: nothing checked a
held build, so nothing could be pushed. FR-F20 asks for repository checks with three outcomes, and
for a failed verify to fail a step, never the item. The design is
[the M4 verify specification](superpowers/specs/2026-10-07-factory-m4-verify-design.md).

**Decision.**
- **Where the checks are declared.** The operator types them in the repository's build setup, one per
  line, with a time limit. Preparation copies both and binds them (`WorkPreparation` version 5), so a
  gate approves the exact commands, in order.
- **Where they run.** A *verify unit* against the kept build:
  - a prepare container in the trusted publisher image rebuilds exactly the checkpoint commit from
    the agent's bundles, in a new volume, with the remote removed;
  - one container per check in the build's agent image, entrypoint overridden to `/bin/sh -c`,
    with only that volume mounted and no credential.

  The commit that passed is the commit delivery pushes.
- **Three outcomes.** `PASSED` when every declared check ran and exited 0. `FAILED` when one exited
  non-zero. `UNVERIFIED` for no checks, a probable missing tool (126/127), the time limit, a
  missing checkpoint, or a verify that could not run. Only `PASSED` for the bound commands
  authorizes delivery.
- **A result gate.** A failed or unverified result opens a gate in every verify mode but `off`,
  `auto` included: the one exception to "auto proceeds" (amended 2026-12-20: not for an item with no checks, below). It is answered with **Retry build** or
  **Stop**. Retry rewinds to build, counts a run, and starts from the failed checkpoint with the
  failure in its prompt.

**Amended 2026-12-20: Accept unverified (artyomsv/code-spire#615).** A build setup with no check commands gave
`UNVERIFIED` / `no_checks_declared` on every build. The gate offered only Retry build and Stop, a retry gave the same
result, and the commands are bound in the item's preparation, so no setup change reached the item. "Only a human
accepts a result that is not passed" was written, and no answer accepted one.
- **The answer.** `POST /api/approvals/{gate}/accept-unverified` with a version, an answer identity and a note; on
  the screen, **Accept unverified**. It is a gate answer (`ResolveGate.acceptUnverified`), so the version, binding,
  expiry, policy and label checks of every answer apply. The gate is stored `APPROVED` (no migration: the state
  column's check is unchanged); the fact is `VERIFY_ACCEPTED`. The rule is `WorkVerifyAcceptance` (contract); the
  orchestrator applies it in `WorkVerifyAcceptances`.
- **Who.** A verified administrator on the dashboard, with a required note (at most 1000 characters). Not a ticket
  command, not a pull request review, not a profile: `autonomous` never accepts by itself. No profile or repository
  setting switches it off; the administrator role is the control.
- **What may be accepted.** `WorkVerification.ACCEPTABLE_REASONS`: `no_checks_declared`, `tool_missing`,
  `timed_out`, `verify_could_not_run`, `runtime_quota_full` (since 2026-12-23), `check_image_unavailable` (since 2027-01-01). Not `FAILED` (a check ran and said no), not `checkpoint_missing` (nothing
  to deliver), not `step_run_failed` (the result names the step before it).
- **What it records.** The result stays `UNVERIFIED`. `WorkExecution.acceptance` (`WorkAcceptance`: gate, operator,
  note, time) rides beside it. `WorkExecution.deliverable()`, a pass or an accepted unverified result, replaces "passed"
  where a plan step completes (`WorkSteps.StepResult`) and where delivery starts (`WorkDelivery`). A new verification
  removes the acceptance.
- **What follows.** As after a pass: the next plan step builds from the accepted build, or delivery starts; no build
  runs and no run is counted. The pull request body names each accepted build, its reason, the operator's name and
  the note; the item's history shows the same.
- **Retry build with no checks.** The dashboard does not offer it for `no_checks_declared`; the server still takes
  it (a ticket command may send it). A plan or build decision says beforehand that builds will stop as unverified: for
  a prepared item from its bound commands, and for a generated item's plan decision from the build setup as it is now
  (`checksDeclared` on the draft read), because a generated item binds its commands only after the plan is approved.
- **Admission is not refused** for a repository with no check commands: the answer above is the way on, and a
  repository may have no checks on purpose.
- **Rejected: accepting a failed check.** A failed check is evidence against the build; the way on is a retry or a
  hand fix. **Rejected: a new gate state.** `ACCEPTED` would need a migration of the state check, and an item that
  waited at a gate before the upgrade must be answerable after it with none.
- **No checks and verify `auto`: skipped, nobody asked** (operator decision, the same day). An empty list is a setup
  somebody chose, not a check that went wrong, and asking after every plan step taught operators to add a dummy
  check. `WorkVerifyAcceptance.skips` needs all three: the effective verify mode is `auto`, the item itself binds no
  command, and the reason is `no_checks_declared`; so a worker that says "no checks" about an item that has some still
  opens the gate. The fact is `VERIFY_SKIPPED` with a `WorkAcceptance` that names no gate, operator or note
  (`byPolicy`). With no command the orchestrator answers the verify itself, in every mode; no run worker is asked. This
  replaces "a profile never accepts by itself" above for this one reason. Mode `approve` still asks.
- **Amended 2027-01-01: a check can have its own image** (artyomsv/code-spire#854, ADR-032 amended the same day). "One container per check in the build's agent image" above is now
  the rule for a check with no tools. A check with tools runs in an image that the run worker makes, or finds ready, before this attempt has a container or a pod. A pull from a registry comes later, just before
  that check: the prepare step has run then, and earlier checks may have passed. They keep their results. When the image cannot be made or pulled, the check does not run: the result is `UNVERIFIED`, `check_image_unavailable`. It never falls back to the agent image, because a pass there would be a pass of something that nobody approved.
  The time for the images is part of the verify's time limit. When that limit ends while an image is made or pulled, the reason is `timed_out`. Live-proven with tool images made on the PC, not yet with the published ones (docs/factory/CHECK-TOOLS-ACCEPTANCE.md).
- **An expired gate is unchanged:** the item stops (`gate_expired`) and its held build is ended, so nothing is left to
  accept; before the expiry, Retry build gives a new gate at the price of one run.

**Consequences.**
- A verify holds one of the run worker's build slots. Its time limit (prepare and checks together)
  is bounded by the run worker's maximum wall clock, which sizes the Kafka ack window.
- `maxRunsPerItem` ends a retry loop of the plan, and the repair limit of the item ends one inside a repair (ADR-045). Automatic retries belong to the plan coordinator (a later M4
  slice).
- The Docker arm enforces no egress for checks, as for builds (UNVERIFIED).

**Rejected.**
- **A repository file (`.codespire` or similar).** A command is control; ADR-036 keeps control out
  of repository free text. Prior art agrees (retrieved 2026-10-07):
  - Copilot's setup steps run from the default branch only.
  - Renovate's `postUpgradeTasks` must match the global-only `allowedCommands`.
  - Codex cloud, Devin and Jules keep commands in operator settings.
  - Sweep, which read free text from the repository, is discontinued.
- **Verifying in the kept workspace.** It can hold files the agent never committed, and cleaning it
  means running git on agent-controlled config (ADR-039).
- **Automatic retries now.** They need the plan coordinator's retry budget; building them twice
  costs more than waiting.

---

## ADR-045 — Declared profile precedence and bounded phase decisions

**Status:** implemented through slices 7–9, including artifact handoff, held publication,
external gate answers and takeover. All seven M3 criteria are independently verified.
Production LAND remains unavailable. M4 slice 1 adds VERIFY (ADR-046).

**Decision.** Operators assign distinct nonnegative precedence numbers to profile identities and
create immutable profile versions. Names select no code path. The lowest-precedence eligible label
selects the displayed profile. An eligible label is current, mapped and attributed to a person on
that work source's allowlist. Missing attribution grants nothing.

The effective vector is never above any applied label in any component.

Meet every eligible label, the pinned admission vector and the current repository ceiling, component
by component: ordinary phases use `off < approve < auto`, delivery uses `off < draft_pr < pr`, and
land uses `off < approve < auto_if_green`. Omitted phases are off. Numeric maxima take the minimum;
zero stops execution. Protected paths take the union, including the publisher's existing immutable
CI floor. Incomparable vectors are valid and compose without widening either one. Precedence is a
selection/display rule and never substitutes for these bounds. A higher-precedence request or a
restricted vector records a durable clamp milestone and a current attention condition.

Gate lifetime is an integer from 1 through 2,147,483,647 seconds. Reject larger values at profile
creation so an accepted policy cannot overflow the persisted deadline during admission.

Admission pins the profile version and effective bounds. Later label edits, allowed-person changes,
account/source changes and ceiling edits are checked at each continuation. Raising authority cannot
widen an admitted generation; an operator must explicitly re-admit. Remote observations happen before
registry locks, and the commit compares source/account/repository and policy revisions. A concurrent
edit or unavailable observation cannot grant permission. This is a fresh check at a phase boundary,
not instantaneous cancellation of an effect already accepted by a remote service.

**Amended 2026-12-25 (artyomsv/code-spire#755; live-tried in part).** An admin may raise the numeric limits of an item
that stopped at one, without a readmission. The act adopts the current numbers of the profiles and the ceiling, or grants
builds to this item only, or both. A grant is added after the meet, so it may exceed every label and the ceiling for
`maxRunsPerItem`; a ceiling lowered later still lowers the sum, and 0 still stops. The pin never falls. Modes, gates and
pinned protected paths stay as admitted. The act is a durable event with the operator, the note and both sets of numbers.
Raising a profile alone still widens nothing.

- **Rejected:** writing the higher numbers into the pinned limits only (the meet still takes the lower profile or ceiling);
  leaving the profile and the ceiling out for such an item (a ceiling lowered later would not stop it); a readmission (it
  replaces the modes, starts the plan at step 1, and is refused while the pull request is open); a table of grants (a
  second source beside the event history).
- Design: [the raise-limits design](superpowers/specs/2026-12-25-raise-item-limits-design.md).

**Amended 2026-12-26 (artyomsv/code-spire#767; built, not live-proven).** Repairs have a count of their own. A repair is a build that keeps
the pull request it changes: a review fix, a land fix, and each Retry build inside one. Each item may have 15, and
`maxRunsPerItem` counts the builds of the plan only. The number is fixed: no profile and no ceiling has it, and only a raise by an admin
gives one item more. `maxRunsPerItem` 0 still stops every build. Time, cost and calls stay one limit for both. The count
survives a readmission, so the total for an item is bounded.

- **Why:** 9 steps and 6 repairs used 15 of 15 builds, and the next repair could not start. A long plan left less room for
  repairs, although it needs more of them.
- **Rejected:** a seventh number in the profile (each stored profile, ceiling and admission lacks it, and an absent number reads as 0,
  which stops all repairs); a count from the history (three readers have only the item); no number (a bad loop can use
  much of a subscription).
- **The price:** an item can start more builds than its ceiling's `maxRunsPerItem` says.
- Design: [the own-repairs design](superpowers/specs/2026-12-26-own-repairs-design.md).

The phase order is `intake → spec → plan → build → verify → deliver → review → land`. Delivery must
precede the existing PR reviewer because that reviewer needs a pushed PR. Slice 8a corrects the
published diagrams and binds fetched tracker artifact digests and build coordinates. A policy permitting a phase does not supply
its implementation. Tests identify their execution capability explicitly; production does not turn a
missing specification, verifier or publisher hold into a successful no-op.

Dashboard gates are encrypted aggregate facts with synchronous query rows. Bind an answer to the
item/generation, phase, policy, authority, item revision and artifact/head. One open gate holds a
dispatch slot. At `now >= expiresAt`, expiry wins, persists refusal
and releases the slot. A stale answer requires a new decision. The winning answer key is idempotent;
a conflicting answer is 409. Resolver identity comes from the verified operator session, never the
request body. Restart sweeps persisted overdue gates; ordinary retries cannot reopen a refused gate.
Expiry takes the same local registry, policy and item lock order as an answer: projection foreign
keys also lock parent rows. It needs no successful remote read to revoke an overdue decision.

**FR-F22 / FR-F25 conflict.** FR-F22 treats a person's commenting as takeover; FR-F25 permits
that same comment channel to carry a gate answer. Gate answers and authorized `/fix` commands
are deliberate workflow actions. Classify and deduplicate them before
ordinary comment takeover. An ordinary comment is neither an approval nor a resume instruction.
A command that fails its authorization checks cannot borrow the gate-answer exception. The tracker
and PR-review channels must prove their own stable actor and current artifact/head before entering
the same decision boundary; the dashboard permission does not grant them authority.

*Amended 2026-12-24 (artyomsv/code-spire#621, artyomsv/code-spire#614).* Takeover is a push to the branch or an activity on the
pull request. A comment on the ticket never suspends an item: the first people who used the channel typed `/approve`, and the
factory stopped the work they wanted to continue. A command never suspends either, on the ticket or, from a person with push access,
on the pull request; a refused one gets a reply on the ticket with the reason, when the ticket's readers can read the command. A ticket command may also be the word alone. It then
binds the one open gate as the factory reads the comment, and only when the comment is more than 30 seconds newer than that gate.
The tracker stamps the comment and the factory stamps the gate, so this is an assumption about two clocks and not a proof: a comment
written before the gate can still pass when the tracker's clock is more than 30 seconds ahead and the delivery is late too. Only the
long form names what its writer read, and it keeps its exact check. The factory does not order the comment against its own comment
on the ticket, because most decisions post none. Every offered command is bound to one gate, and a comment that waited until that
gate ended is sent without it. An unreadable permission gives
no authority and does not suspend. Only a measured refusal leaves a pull request comment to the takeover rule.
A comment that only some people can read, or whose readers are not known, gets no reply: the reply names the command and everyone who reads
the ticket reads it. The same rule holds for a command on a pull request. The ticket answers it only when both are in one repository of one
forge, by the stored kind, host and repository, and when that kind of forge gives issues and pull requests the same readers: GitHub does,
GitLab does not, and a Jira project can have other readers. A reply on the pull request itself was not built: the command keeps its receipt, and the
dashboard shows the decision. A reply with the same restriction was rejected. Each tracker states the restriction in its own way, the
factory's account may not be allowed to set it, and a reply that loses it on the way discloses the command.
The readers of a comment can change while its reply waits, so the answer from the time of the command is not enough: `WorkSource.reply` names the
comment, and its adapter asks the tracker last, just before the write. Only a clear yes posts. A tracker that cannot restrict one comment (GitHub) is not asked, which costs it no request.

All three channels enter `ResolveGate` and persist `GATE_RESOLVED`. Tracker answers require an exact
`/approve <gate-id> <generation> <artifact>` or `/reject` command (`-` explicitly binds an absent
artifact), by a person allowed in that source. Signed GitHub/GitLab comments and authenticated Jira
Cloud comment polling carry only coordinates, the stable actor and parsed command, never prose.
Jira Data Center cannot prove person identity here. Native PR review answers are restricted to an
open land gate and the linked PR's current head. GitHub re-reads the named review, the person's
latest decisive review and open PR state; other forges visibly disable native approval answers.
An unmatched PR approval is not a resume command and cannot reactivate a suspended item.

Takeover compares stable identities recorded for the item/build, including the tracker writer's
separate namespace. Display names, commit author text and replacement accounts do not redefine a
recorded bot. Missing origin suspends conservatively, and unrelated repository/branch/PR activity
does not target the item. Takeover supersedes gates, releases reservations, refuses unstarted
effects and durably requests a publication revocation. The worker commits that revocation before
stopping compute; fresh permits, restart and orphan salvage cannot restore publication authority.
M1 cancellation alone is insufficient because it can salvage and publish.

An already executing remote publication cannot be recalled. Its observed push/PR remains recorded
without completing a suspended item's phase. Webhook receipt is not atomically ordered with a
remote human push. Operator resume requires a verified subject, expected item revision and note,
re-fetches tracker/repository/head evidence, re-resolves policy and starts a new bounded generation.
A moved head discards the old preparation and requires fresh artifacts. Any required gate opens
before execution. Old runs retain their publication revocations. A retired item cannot resume;
its replacement needs a new identity and admission.

**Consequences.** The UI displays requested profile, ceiling, actual modes, limits and clamp reason;
it does not invent a profile name for a composite vector. Usage and attempt identities persist across
re-admission. Dispatch reservations constrain local work and do not erase the existing documented
softness of monetary limits while remote work is in flight. M3's accepted journey proof remains at
the prepared plan/build boundary, with actual publication hold proved separately in slice 8b.

---
## ADR-044 — Stable identities for person policy and repository fix overrides

**Status:** identity and override editing implemented in M3 slice 3; effective push authorization
implemented in slice 4. Criteria 7, 6 and 5 are independently verified.

**Decision.** Resolve people with the selected account's credential. GitHub/GitLab handle lookup
must match exactly; Bitbucket/Jira use explicit selection where their API exposes candidates.
Repeat resolution and stable-ID verification on save. Lock the account through the write so
credential/origin edits cannot replace the resolving identity midway. Cache only display metadata,
refresh by ID and report stale labels without assigning a new ID after a handle changes hands.
A policy-bearing account cannot change forge kind or origin until its people are removed.

Repository ALLOW/DENY overrides have one row per stable actor and optimistic revisions. Legacy
numeric GitHub/GitLab IDs, or stable IDs observed on that repository's actual review history,
become grants. Other strings need repair. These grants never replace target, branch, observe-mode
or spending checks. The shared person control is reusable by work-source registration, which
is introduced in slice 5; source authority must remain scoped to that source.

For /fix, reject an unknown actor or unusable repository/reviewer first. Then apply an explicit
deny, an explicit grant, or a fresh effective push measurement, in that order. Unknown permission
refuses. Slice 5 replaces the initial pessimistic lock: a short transaction snapshots repository,
account and actor-policy revisions, the bounded remote read holds no database transaction, and a
second short transaction checks the revisions. Rotation, rebinding or an override edit discards the
measurement as PERMISSION_UNAVAILABLE. Operator saves do not wait for the forge. The total identity/redirect/
pagination budget is 20 seconds and cancellation stops unfinished work; successes are not cached.
Only /fix leaves the legacy common author-list gate. Review, finding and conversation eligibility
continue to use that account list, matching stable IDs only. A numeric username cannot impersonate
a different actor's stored ID. Target/finding, self-loop, observe/archive, spend and fix caps remain.

No credential elevation or secret response is introduced. Capability prerequisites are visible
in the person control, with separate per-forge evidence limits in UNVERIFIED.

---

## ADR-043 — Tracker authority and durable work-item bookkeeping

**Status:** implemented through slices 5–9: source parity, tracker effect recovery, policy gates,
build handoff and external answers. [M3 acceptance](factory/M3-ACCEPTANCE.md) links the measured
evidence; live tracker behavior remains in UNVERIFIED.

**Decision.** A source names an explicit credential, tracker origin and stable project ID, and one
target repository. Its stable actor allowlist belongs to that source; account authors and reviewer
permissions do not grant label authority. Signed ISSUE hooks have a source/repository binding and
publish normalized control facts on `cs.work-integration`, keyed by the stable work-item ID.
No raw webhook body or ticket content crosses that durable channel.

The ID hashes versioned, UTF-8 length-prefixed SCM coordinates and stable tracker coordinates.
Mutable issue keys, credentials and titles are not identity. The bounded subject fits `RunIds`.
Work events use a separate domain type and `cs.work-events`; they cannot be decoded as review
domain events. The existing encrypted `event_log` stores both kinds under separate stream IDs.

Current labels are reconciled with the complete bounded audit, including removals and re-additions.
An incomplete or ambiguous history cannot establish an applier. A verified actor hint may remain
visible with origin UNATTRIBUTED; it grants nothing even when the hinted actor is allowed.
Missing ID, unknown attribution and unlisted actor have separate refusal reasons and mutations.
Webhook intake and scans use the same evidence and policy path. A second current-label fetch
detects changes during the observation; external revocation cannot be globally atomic with a
local commit. Source, account, repository and policy revisions are checked under a short lock
after the remote reads, and stale observations are discarded.

Profiles have immutable numbered versions and operator-owned unique precedence. Names select no
behavior. Missing phases are off; the effective vector meets every eligible label, the combined
mode vector at admission and the current ceiling. Admission retains the selected version and
every effective mode, so removing another restrictive label cannot widen the original grant.
An admin may raise the numeric limits of a stopped item, never its modes (ADR-045, amended 2026-12-25).
Events retain applied-label provenance and all local authority revisions. The detail screen
shows these restrictions separately from the display profile. Automatic specification waits
for real input; disabled and approval modes remain stopped or explicitly unavailable.
Missing M4 executors never become successful no-op phases. Slice 7 completes caps, approval gates
and the transition policy surface; slice 8 supplies the explicit artifact/build handoff.

**Atomicity.** The lifecycle alone decides work domain events. JDBC event append, projection,
delivery dedupe and encrypted notification outbox participate in one JTA transaction. A scan
page advances its cursor in that transaction only after all observations reconcile. Notifications
are at least once, with stable event IDs; no run command is emitted by this admission slice.
The injected projection-failure test proves rollback after append, and its separate-transaction
mutant proves that a surfaced exception alone is insufficient.

`work_item` retains coordinates, profile/version, phase, workflow status, reason and revisions.
It has no body or tracker-status mirror; its title is the one exception, amended below. Detail retrieves tracker content separately, so
an inaccessible tracker cannot hide durable workflow history or masquerade as deletion. Gates
and later effects retain item/generation references; ticket-derived sensitive payloads stay under
the existing Tink encryption boundary with stream/effect associated data.

**Amended 2026-12-24, for titles only (artyomsv/code-spire#643, operator decision 2026-12-21).** The list asked the
forge for the title of every row on every visit, and a read that was slow or failed left a bare number. So
`work_item.title` (V172) now keeps the title, encrypted with Tink under `work-item:<id>:title`.

- **It is a copy for the screens and no evidence.** No decision, identity, digest or prompt reads it. It is in no event, outbox row,
  Kafka message or log line. A specification is still composed from the ticket as it is read at that moment.
- **An observation writes it, never a screen.** The scan takes it from the list page, so a ticket that needs no read of its own is
  covered, and each full read of a ticket (scan or label delivery) keeps the title it saw. The same title
  encrypts to other bytes each time, so an unchanged title keeps its stored bytes: a blind write would send a change notice on every scan.
- **The tracker's time decides which read is newer, not the order in which reads finish.** A list page can be read before a rename and stored
  after the delivery that saw it. So the ticket's own time of its last change (`updated_at`, in Jira `updated`) is stored with the title, and an
  older read is dropped. GitHub gives whole seconds: of two reads with the same time, the one that finishes last wins.
- **It is shown only while the account that saw it still reads the tracker.** A new account may not be allowed to read a confidential ticket,
  and neither may a new token of the same bot. So `title_account` names the account, its bot and its token (a digest of the stored ciphertext, which is
  new at each save of a token). When one of them changes, the title counts as none, also in the comparison of times, until the ticket is observed
  again. The check is made at each read, so changing an account locks no item. An edit that keeps the token keeps the titles, and a source that
  returns to an account whose token did not change shows what that same token saw.
- **It is not shown where the live read would be refused.** While the source, its repository or its account is switched off, the title counts as
  none. When the tracker itself answers 401, 404, or a 403 that is no rate limit, or 410 for a ticket or the ticket list (GitHub, when Issues are switched off), the titles that this read covers are hidden: all of the source for
  its repository, project or ticket list, one for a ticket. `WorkTitleAccess` sees this around the one client that every tracker read uses, and each comes back when the
  account has seen that ticket again (the amendment for artyomsv/code-spire#644 below). A rate limit, a timeout and a server fault hide nothing, because they say nothing about access. The
  label audit alone hides nothing: the ticket is always read again right after it, and that answer decides.
- **A refused ticket makes the same client ask the list, once.** A scan with a pending batch reads the next ticket and not the list. With GitHub Issues
  switched off that ticket answers 410 at each scan, while the repository still answers, so nothing would tell that all tickets are refused. The list decides:
  when it is refused too, all titles of the source are hidden; when it answers, for example because only that ticket was deleted, only that one is.
- **A ticket that the list leaves out is read again in its turn.** A list says nothing about a ticket that it omits, for example a GitLab issue made
  confidential, and a list of changes omits every unchanged one. So after each scan pass that ended normally `WorkTitleRecheck` reads 3 tickets that the pass did not return, the one checked longest ago
  first, with the source's own client. A refusal hides the title and a good answer stores the present one; nothing else changes. The number is
  fixed, so the cost does not grow with the items (about 48 requests an hour for one source, part of the scan's request budget) and the delay does (`docs/UNVERIFIED.md`). To read every
  stored ticket in each pass was refused: artyomsv/code-spire#638 removes such reads, because they used up the bot's request limit.
- **It has no lifetime.** Checking a finished GitHub ticket again can take hours, so titles that expire would leave exactly the items that
  this change is about with a bare number. An enabled source is read about every five minutes, and that read finds a lost repository. The dashboard already
  shows the stored findings of a review to every viewer without a new permission check at the forge (`GET /api/reviews/{workspace}/{slug}/{pr}`).
- **It never stops anything.** Titles are written under a savepoint, so a title that cannot be encrypted or stored undoes the titles alone
  (SQL `SAVEPOINT` statements, because the pool refuses `Connection.rollback(Savepoint)` inside a JTA transaction); the decision or the scan page beside it commits, and the next observation tries again. A title that cannot be decrypted counts as none: the
  row shows the ticket's number, and the next observation writes it again. A row that another transaction holds is left for the next observation, because the scan holds
  the source's lock and that transaction may wait for it.
- **The item's page shows both titles when they differ.** Its heading is the stored title, and its Ticket section names the title that the
  tracker has now, so a rename that no scan has seen yet explains why the specification counts as changed.
- **The body and the comments of a ticket stay unstored,** and so does its status.

**Amended 2026-12-24, for label names and the search of the list (artyomsv/code-spire#644).** A person searches by ticket number, title and label name. So
`work_item.labels` (V180) keeps the names of all labels of the ticket, encrypted under `work-item:<id>:labels`, and the orchestrator decrypts the titles and the labels
of the items that the filters select, in memory and in the snapshot of the list.

- **All labels are kept, not only the ones a policy maps.** An item's event has the labels that its policy saw, and leaves the others out. To read the labels from the
  events would miss `customer-reported` on a ticket that `automation` admitted, and would let one damaged event stop a search.
- **They follow every rule of the title above.** The same read of the tracker gives both, with no request of its own, so they share the account, the times that show or hide them and
  the savepoint. A list that does not give all labels replaces none, so each value has its own time of the read it is from. They are a copy for the search and no evidence: the policy still reads the labels and their history from the tracker.
- **A search key in the database was refused.** Keyed hashes of the words find whole words only, not a part of one. They also show in the clear which
  tickets share a word and how often each word occurs, and they would need a backfill and a new hash of everything with a new key.
- **The search uses the same reader as the screens,** so it finds a title exactly when the list shows it, and a label under the same conditions. Otherwise a person could guess the
  title of a ticket that the tracker refuses, word by word.
- **The words are ticket text, so they travel in the body of a POST that changes nothing.** Web servers and proxies log the address of a request, and the format of nginx's error log is
  fixed. To cut the query out of each log was tried first and refused: it needs a rule in every log on the way, and one of them cannot have it. The words
  stay in the dashboard's own address, after the `#`, which a browser does not send. They go into no exception, log line or SQL statement of the orchestrator.
- **Four searches run at a time, and a waiting one holds no connection.** One change notice repeats the search of every open screen. Without a limit they could take all
  connections from the factory and the other screens. A 503 that a person can try again is the smaller harm.
- **One rule says when a title and its labels are shown: the account has seen the ticket after the newest refusal of the ticket and of its source.** It replaces the two flags of artyomsv/code-spire#643. A good list of the source
  is not enough to show its tickets again, because it can leave out one that the account may no longer read. Only a read of the ticket, or a list that names it, counts.
  - The rule needs three times, the good and the refused one of the ticket and the refused one of the source. The source has no time of a good list: when the ticket was seen after the
    source's refusal, the source is readable.
  - Each time is when the read began and not when it ended, because a slow answer can be an old one. It is the database's clock, because several orchestrators can read. The tracker's own time of the change cannot
    do it: a refusal has none. Each only moves forward, in one statement, so it does not matter which of two reads is noted first.
  - What is stored has times of its own. A read that carries no labels says that the account may see them, and not what they are.
  - A list that is asked only because a ticket was refused shows nothing, also when it names that ticket: the refusal of the ticket is the more direct answer. The next scan decides.
  - A hidden ticket has its turn in `WorkTitleRecheck`, or a closed one would never come back. So a deleted ticket takes a turn again and again; the 3 reads for each pass stay the bound.
- **A found item whose history cannot be read is shown by its row.** That includes an event that can be read and lacks a field which the view needs. The words can bring it onto a page that the plain list would show without it. To leave it out would make the total and
  the pages untrue, and to count it out would mean reading every history of every match.
- **The cost grows with the list,** see docs/DATA-MODEL.md. When it becomes too much, keep the decrypted titles in the orchestrator's memory before adding
  anything to the database.

---

## ADR-042 — Repositories own coordinates and explicitly bind role accounts

**Status:** implemented through M3 slice 2. Runtime resolution uses explicit repository bindings.
The old account key and workspace-by-role check are removed; the populated workspace column
remains rollback evidence until slice 10.

**Decision.** A repository is identified by `(scm_type, forge_origin, workspace, slug)` and has
its own UUID. Forge origin is the canonical HTTP(S) scheme, host and non-default port, with no
API path suffix. Nested namespaces stay in workspace. `repository_account` binds at most one
REVIEWER and one FACTORY account. Configuration may leave either role empty or select a disabled
account; resolution requires an enabled repository and enabled account of the matching kind,
origin and role. Known reviewer/factory identities must differ at binding time and at resolution,
including after credential rotation. Account UUIDs,
ciphertexts, `provider:<id>` AADs and context source references are preserved.

**Why.** The former `(type, workspace, role)` account key conflates credentials with repository
selection and cannot distinguish hosts. Explicit references support credential rotation without
reassigning repositories. Repository edits use revision checks; account deletion names its
referencing repositories, and changing a referenced account's kind/origin is refused.

**Bridge.** V60 snapshots legacy account assignments without changing existing serving resolvers.
The gateway retains ownership of webhooks and credentials. Its V3 transactional outbox publishes
typed, revisioned `RepositoryRegistration` metadata on `cs.registry-integration`, keyed by
registration UUID. Broker acknowledgement marks an outbox row sent; duplicate delivery and stale
revisions are harmless. Consumer failures use the existing DLQ with a registry-specific replay
route. No webhook secret or routing key appears in this event.

An unambiguous legacy match with an evidenced origin creates bindings once; subsequent snapshots
preserve operator edits. A workspace alone never establishes a host. Conflicting or missing origins
become attention rows with explicit mapping repair. A bounded history sweep uses persisted review
URLs as origin evidence and links reviews/runs, including repositories observed through legacy org hooks. Org
auto-enrollment ends at cutover: verified unregistered deliveries create attention naming the
repository, origin and source registration, with a prefilled Register action. Registration
snapshots alone do not create repositories after cutover.

**Rollback evidence.** Keep the old account key and populated workspace in slice 1. Slice 2 drops
the key/checks and all runtime reads, but retains workspace untouched until slice 10. Before any
dev upgrade, preserve a verified full database dump and the matching keysets. The repeatable
commands and real credential continuity probe are in the M3 plan; `.handoff/` survives sessions.

**Cutover.** Signed gateway deliveries carry kind/origin/registration provenance on the new
`cs.repository-integration` topic. REVIEWER deliveries enter the review lifecycle; FACTORY
activity is forwarded separately; ISSUE requires a work source and is reserved for its later
slice. A repository has at most one webhook per kind. Gateway V4 preserves existing keys,
ciphertexts and rejection history. Raw legacy SCM deliveries are dead-lettered with a repair
reason, never assigned credentials by a workspace match. Existing review IDs and credential
transport AADs retain their original namespace split, including nested GitLab paths.

**Proof.** Criterion 7 uses the named resource, fresh-schema gateway and UI tests in the M3
plan. `RepositoryResolverCutoverTest` observes each dispatch entry at the actual database-backed
credential boundary; separate choreography suites exercise subsequent commands.
`AccountWorkspaceIsUnusedTest` scans runtime SQL, including SELECT-star mappings. The mutation
ledger and real-row rollout measurements are in `.claude/reviews/global/factory-m3-slice2.md`.

---

## ADR-041 — Credentials live on accounts; context sources reference an account

**Context.** `context_provider` copied the credential shape of `llm_provider`: a key without
an identity, workspace, role, or reference to the forge account representing the same bot. No ADR
chose that separation. It made rotating one bot's token a change to several unrelated rows.
ADR-035 already calls for one account whose rights are narrowed by the adapter receiving it.

**Decision (2026-09-12, #148).** `scm_provider` is the machine-account credential registry,
including Atlassian accounts. Context sources retain their own URL, project keys and path
allowlists, and reference it through `account_id`. One token rotation reaches every referring
source; disabling an account stops resolution of all its sources. Referenced accounts cannot be
deleted until those sources are reassigned or removed. Sources and accounts must share an origin
and use compatible kinds and authentication, so selecting an account cannot send its secret to
an unrelated host.

**Role remains a non-null scalar.** REVIEWER and FACTORY never share a row. **ADR-038 is
unamended.** CONTEXT is an explicit third role, with NULL workspace; reviewer and factory rows
still require workspace. A nullable role would reopen the accidental role-loss bug recorded in
HISTORY. Atlassian accounts have CONTEXT role, with no role selector in the form. Forge accounts
of any role may supply compatible context readers. ADR-035 is satisfied rather than changed:
the adapter determines the operation it performs with the account's credential.

**Migration crosses the encryption boundary in application code.** V59 changes the schema;
after CDI initializes Tink, a startup reconciler decrypts each legacy row with
`context-provider:<source-id>` and encrypts it with `provider:<account-id>`. Account insertion
and source reassignment commit in one transaction per row. Equal plaintext credentials at the
same origin, with the same kind and authentication identity, can share a migrated account;
different credentials stay separate. Failures leave the original ciphertext for the next startup,
log only the row id, and do not stop other rows. Legacy columns remain for one release under an
XOR constraint; removal waits until reconciliation has succeeded everywhere. No SQL ciphertext
copy can substitute for re-encryption with the new AAD. Retaining those columns supports retry
of failed rows, not application downgrade: successful rows have cleared their old credentials.
Unrecognized legacy code hosts remain unmigrated for explicit account selection, with a named
Attention entry linking to the source.

**Scope detection is advisory.** Missing introspection means unknown, distinct from an empty
reported scope list. Fine-grained GitHub and classic Atlassian tokens offer no usable scope report
here, and scopes alone never prove access to a repository. Registration and manual account Check
attempt to read scopes each time. A successful response records the report and observation time;
a failed probe preserves the previous report and its timestamp, so a transient outage cannot
erase standing advice or pretend it re-observed the scopes. Insufficient reported scopes produce advice,
never a refusal or a green authorization claim. Introspection currently makes a separate bounded
HTTP request; live credential-family gaps are recorded in UNVERIFIED. Kind dispatch stays in
`ProviderClients`, the ADR-020 composition root. Code readers consume the account's explicit
platform on the encrypted `ContextCredential` wire record instead of guessing from its hostname.

**Deliberately deferred.** Workspace remains on the forge account: moving it to repositories is
M3, as are per-repository push-rights verification and resolving typed `@handle` allowlists to
stable ids. Multiple accounts per `(forge, workspace, role)` remain unavailable. Nothing checks
credentials on a schedule. This migration does not alter `ProviderRegistry.resolve`,
`MachineAccounts.resolve`, or gateway behavior. Deploy orchestrator and worker together for the
new platform field; old queued code credentials without it skip only code context, preserving
other sources and repository rules. Fresh dispatch restores code context with an explicit platform.

---

## ADR-040 — A fix run may push to the branch it forked from, but only an open pull request's own source branch

**Context.** M2's premise is that a fix for a review finding lands where the finding lives, so
ADR-019 reconciliation closes it on the next round. Reconciliation is keyed **per review**, and a
new pull request is a new review with no prior run — so a fix delivered as a second pull request
leaves the finding that caused the work open forever, while the second pull request claims to have
fixed it.

M0's publisher refuses exactly that push. `PublisherConfig.branch(...)` refuses any branch outside
`spire/` and any branch equal to the base, and its javadoc calls both **security controls rather
than hygiene**: the publisher holds the only write credential in the run unit, and the push gate
judges *paths*, not *refs* — so a command naming `main` as the branch would have fast-forwarded the
default branch with whatever the agent produced.

So the milestone's exit criterion and the milestone-before-it's security floor are in direct
conflict. Neither author could see it: M2's wording predates the publisher by a day, and the floor
was written to stop a *different* caller — an orchestrator naming `main` — not a legitimate one
naming a human's feature branch.

**Decision.** The publisher gains one additional accepted shape. Nothing else changes.

**1. A second mode, explicitly requested, never inferred.** `SPIRE_BRANCH_MODE=existing`; absent
means the M0 behaviour, unchanged. In that mode and only in that mode, `branch == base` is permitted
and the `spire/` namespace requirement is lifted.

The publisher could instead *infer* the intent by noticing `branch == base`. An inference is a
default, and a default is what an orchestrator bug reaches by accident. An explicit mode means the
dangerous shape is only reachable by a caller that named it.

**2. The floor survives in both modes.** The pull request's destination branch is passed as
`SPIRE_PROTECTED_BRANCH` and refused as a push target, as are the conventional trunk names `main`
and `master`; a branch must still be a name git accepts. These are the checks that survive an
orchestrator bug, so they do not move.

**The trunk half is a convention list, not a truth, and saying so is the point.** A deployment
whose trunk is `develop` or `release/2026.1` is not in it. That is exactly why the destination
branch arrives as its own variable: the orchestrator READ the pull request and knows the real
answer, while the publisher must not be able to make an API call to find out. The list is what
survives an orchestrator that forgets to pass one; the variable is the truth. An earlier draft of
this point claimed the refusal covered "the repository default branch", which promised more than
the code delivers.

**3. The proof that a branch is a real pull-request source branch is the ORCHESTRATOR's.** The
publisher makes no API call — it holds a write credential and under ADR-039 does the least it can.
The orchestrator resolves the target from `review_status` (the review's own source branch, `pr_state`
`OPEN`, matching `provider_type` and repository) and refuses to dispatch otherwise. The publisher's
refusals are a floor, not an identification.

**4. A non-fast-forward is an outcome, never a force push.** The human owns that branch. The
`NON_FAST_FORWARD` failure cause already exists; a fix run that loses the race reports it and is
re-dispatchable at the new head. Forcing would discard a person's commits to deliver a machine's.

**Rejected: keep the floor, open a second pull request.** Cheaper, and it defeats the milestone for
the reason in the context above. An operator would see a green fix and an open finding with no way
to tell which is true — worse than not shipping the feature.

**Consequences.**

- Fork pull requests are **out of scope** for `existing` mode: the machine account cannot be assumed
  to have push rights to a contributor's fork. Those get a `spire/` branch and a new pull request,
  and the documents must say plainly that reconciliation does not join there.

  **Enforced, not merely stated.** When this ADR was written nothing in the deployment recorded fork
  provenance, so the rule was a sentence a reader had to obey rather than a check — and a fork's
  source branch NAME would have resolved against the base repository, creating a stray branch or
  landing a machine-authored commit from a different diff on an unrelated branch of the same name.
  All three ingresses now read it (two repository full names on GitHub and Bitbucket, two numeric
  project ids on GitLab), `V55` gives it a column, and `FixTargets.isPushable()` refuses on it.
  The gateway asserts the three agree, because one provider spelling it backwards would let forks
  through on that SCM alone while its own per-provider test passed.

  **The column is nullable, and that is the same decision as ADR-023's "unknown is never zero".**
  V55's first draft defaulted it to `false` and argued the default was safe because nothing read
  the column yet. That was true for one day. A row written before V55 came from a deployment that
  could not tell a fork from a branch pull request, so `false` would not be a reading of that row —
  it would be a guess the migration made and the gate then treated as an answer. Old rows say
  NULL, `FixTargets` refuses them with a cause of their own (`PROVENANCE_UNKNOWN`, worded as "push
  once and try again" rather than "your pull request is a fork"), and the next pull-request event
  writes the real value. The cost is one refused `/fix` on a stale review.

- **What the review row says is what the deployment last SAW, not what is true now.** `pr_state`
  is written `OPEN` by every pull-request event, so a redelivery after a merge flips a closed pull
  request back to pushable; `source_branch` and `from_fork` age the same way. Point 3 makes the
  orchestrator the identification, and this is the bound on how good that identification can be
  without a dispatch-time re-read from the forge — which the orchestrator may do and the publisher
  may not. The same re-read would close the shared-long-lived-branch gap (a `develop → main`
  release pull request is a truthful row whose SOURCE is a branch several people share, and this
  ADR's "the destination is the truth" covers `develop` only as a destination). Both are recorded
  in `docs/UNVERIFIED.md` and `techdebt/spire-orchestrator/3-3-a-long-lived-shared-branch-passes-`
  `every-fix-check.md`; they want one design, not two.
- Findings on a default branch (no pull request) are the same case, for the same reason.
- The negative half needs tests: `main` and the destination branch must still be refused **in**
  **`existing` mode**. That half passes trivially if a variable is renamed, which is the failure
  shape this repository has paid for repeatedly.

**Amended 2026-12-24: `/fix` is a setting of the repository (artyomsv/code-spire#625, decided by the operator on 2026-12-20).** Two
variables of the deployment named the harness and the model of every fix, and only an API key could pay.
- **One switch for each repository, and nothing else to choose.** A fix changes the code that a build would change, so it runs on the
  repository's build setup, whole: harness, model, thinking level, agent image and payment. A second model setting for fixes would be a
  second place to forget.
- **On with no build setup is allowed to be saved and refused to run.** The Factory tab says so when the switch is turned on, and the
  bell has a row while it lasts. The variables are no fallback: a fix on another model than the screen shows is worse than a refusal.
- **A seat pays by the rules of a build**, because both ask `RunFunding`: no cap, a resting seat refuses with its time, and never an API key
  in its place (ADR-031).
- **The upgrade keeps `/fix` on where it was on.** With both variables set, the first start switches on every repository that exists, once.
  After that they only cause a warning at each start while one is set, and they are removed in the next release.
- **What a fix runs with is read in one statement** (`FixSetups`): the switch, the build setup, the internet setting and the accounts. A switch
  read before the setup could join an old "on" with a payment that was saved after it was turned off.
- **The usual lasting causes are said before anybody types `/fix`**: the repository or the switch, the build setup, both accounts, the model
  and its payment, and Observe mode. What ends by itself is left to the refusal of the command.
- Who may type `/fix`, the caps for each finding and review, and where a fix may push do not change.

---

## ADR-039 — The run environment clones itself, checkpoints continuously, and the gate runs in a clean clone

**Amended 2026-12-17: on Kubernetes the checkpoint is not continuous.** Part 3 below holds for the Docker arm, whose
publisher runs beside the agent. On Kubernetes the publisher runs once, after the agent (ADR-052, step 2 amendment). It
gates every bundle and pushes the last one. So a gate trip does not stop the agent early, and an agent whose worker or node
dies has pushed nothing. Parts 1, 2 and 4 are unchanged.

**Context.** The first draft had the run worker clone a repository into its own filesystem and
bind-mount it into the agent container. Two separate lines of evidence killed that design on the same
day.

*A measured spike.* Codex was run for real inside a container: it authenticates, answers, edits files
and commits, verified by inspecting the repository rather than trusting the agent's report. But its
own sandbox does **not** work there — Codex ships **bubblewrap**, and Docker's default seccomp profile
refuses the user namespace it needs. An earlier probe had measured **Landlock** and concluded the
opposite; that probe tested a primitive Codex does not use as its boundary. Worse, Codex does **not
fail at startup** when its sandbox cannot initialize, so the failure is invisible until a command
runs. Full evidence in `docs/factory/RUN-TOPOLOGY.md` §1.

*An operator objection that was sharper than the design.* A bind-mounted workspace makes the worker
**stateful**: only the replica that started a run can finish it, a node reschedule mid-run destroys
the work, and Kubernetes would need RWX shared storage. The orphan watchdog ADR-029 specifies
**cannot salvage a run whose workspace lived on a dead node** — the design contained a recovery
mechanism its own storage model defeated.

**Decision — four parts.**

**1. The container is the only sandbox.** Keep Docker's default seccomp profile; run Codex with
`--sandbox danger-full-access`. Enabling the inner sandbox costs the outer one, which is a bad trade
when the container already confines writes by mounting only the workspace. Leaving `workspace-write`
set where bubblewrap cannot run is the worst option of the three, because the operator would believe
in two boundaries, have one, and learn otherwise only when a command executed. `danger-full-access`
means *Codex adds no boundary of its own*, not *there is no boundary* — so the container must be
genuinely restrictive: non-root, only the workspace writable, no Docker socket, dropped capabilities.

**2. The run environment clones itself and is destroyed.** No shared storage, no workspace on any
worker's disk. An init container clones the branch, the agent works, the pod ends. The worker becomes
stateless and **any replica can observe or salvage any run**, because run state lives in the pod until
it is pushed, and after that on the forge.

**3. The branch on the forge is the durable checkpoint, written continuously.** The agent commits as
it works — instructed by the prompt, backstopped by an autosave loop in the container that holds no
token — and every commit is gated and pushed within seconds. A single handoff at the end would mean a
pod lost at hour three loses everything, which is exactly the second most common failure in the field
data this design learned from. Continuous pushing also makes the gate **fail-fast**: the first commit
touching a protected path trips it at minute four rather than minute 180. A gate trip terminates the
run; the branch keeps the safe prefix.

**4. The gate runs in a clean clone, and that — not the location of the push — is the control.**
An earlier draft argued at length about which process should push. That argument was wrong. What
protects the repository is the **gate**: diff the branch against its base, refuse if a changed path is
protected. It works wherever the push happens. Location matters for exactly one thing, and the
relevant unit is the **directory**, not the pod:

> Never run git-with-a-token inside a directory the agent could write to.

Git **executes scripts it finds inside a repository** — `.git/hooks/*`, and config keys such as
`core.fsmonitor`, `diff.external`, `filter.*.clean`, `uploadpack.packObjectsHook`. Anything running
git with a credential in the agent's directory can be made to run the agent's code. Defending that by
enumerating dangerous keys is a blocklist, and git has been extending that list for a decade.

So the agent hands work over as a **git bundle** — objects and refs, carrying no config and no hooks —
and the publisher fetches it into its **own** clone, diffs, and pushes. It never mounts the agent's
workspace and never checks out a working tree, so agent-controlled data never becomes files on the
publisher's disk. The escape is not mitigated; it is structurally unavailable.

**Why a git hook cannot be the guard**, since it is the obvious first idea: the agent can delete or
neuter it (it is a file in the directory the agent writes to), `git push --no-verify` skips it, hooks
are not cloned so something must install one into the untrusted directory, and a client-side hook
asks the pusher to check itself. Forge-enforced push rules — GitHub push rulesets, GitLab push rules,
self-hosted `pre-receive` — are the legitimate server-side version and the right **second** layer,
but they are the customer's repository settings, differ per forge and are sometimes paywalled, so
they cannot be the primary control.

**Everything leaves the pod as a log stream.** Run events from the agent's stdout, the push outcome
from the publisher's stdout. No `exec`, no file extraction, no shared storage between pod and worker —
which is what keeps the worker stateless in the first place.

**Two credentials, never the same secret in both containers:** a **read-only** clone token in the
init container, and the **write** machine-account token (ADR-038) in the publisher. The residual risk
is stated rather than hidden — a write credential lives in the run pod — and it is accepted because
the realistic path to it, through git, is closed by part 4.

**Consequences.** `spire-workspace` runs inside the publisher image rather than in the worker, and a
small `spire-publisher` deployable joins the module map. `spire-run-worker` loses all git handling and
becomes a dispatcher and log reader. The Docker arm must create a multi-container unit sharing a
volume; the Kubernetes arm needs **≥ 1.29** for native sidecar termination, or an explicit sentinel
file below that. Bundle size must be capped — an agent can write an object bomb, and an unbounded read
is a denial-of-service on the publisher.

**One question deliberately left open:** whether Codex reports token usage incrementally or only in
its final summary. If only at the end, a killed run's spend is never recorded — real money spent, and
the ledger blind to it, which is the shape ADR-023 exists to prevent. It must be settled before M1
records charges.

---

## ADR-038 — The factory pushes as a dedicated machine account, and "factory-authored" is an attribute rather than an inference

**Context.** An adversarial review of the factory design found that the reviewer would **silently skip
the factory's own pull requests**. The only SCM credential a deployment holds is the provider registry
token, whose resolved identity is the review bot; `IntegrationSaga` gates pull-request events on the
per-provider author allowlist — *"unlisted authors never get touched"* — so on any deployment with a
non-empty allowlist, which is the configuration the factory's own threat model encourages, every
factory pull request is skipped with a timeline note. M2's whole premise is that the reviewer reviews
what the factory built.

The obvious repair is worse than the defect. Allowlisting the review bot grants it allowed-author
authority **everywhere the allowlist is consulted** — pull-request events, `/review`, `/finding`, the
new `/fix`, the archived-notice trigger, and under ADR-033 the future labeller check. The bot could
then command itself. That is the widening ADR-036 forbids, and this project already carries a
self-loop guard because the class is real.

**Decision.** The factory pushes and opens pull requests as a **dedicated machine account**,
registered separately from the review bot, with its own credential in the same encrypted registry.

Consequences that make this the cheap option rather than the expensive one:

- The machine account can be allowlisted as an author **without** the review bot gaining any
  authority. Two identities, two authority sets, no special case in the allowlist logic.
- `FR-F22` human takeover becomes a robust identity check. "A person pushed to this branch" is
  decidable when "not the machine account, not the bot" is a fact rather than an inference from
  recorded commit SHAs.
- On GitHub App deployments this is close to free: an installation token already authors as its own
  bot identity, so the second identity may cost no second account.
- On Bitbucket and GitLab it costs the operator one additional account and token. That is real
  friction and is documented as a prerequisite rather than discovered at first run.

**`factory_run` records the identity it pushed as, and the review row records that its pull request is
factory-authored.** Neither is inferred from an account name. An account can be renamed, reassigned or
shared; an attribute written at the moment of authorship cannot drift. This is the same reasoning that
made `pr_state` its own column rather than a value in `status`, and that made `origin` a field on a
conversation-derived finding rather than something reconstructed later.

**This does not weaken the one-bot-per-workspace story.** ADR-001's claim is that one bot reviews every
pull request without per-seat licensing, and that is unchanged. The machine account writes; the bot
reviews. They are different jobs and it is correct that they are different identities — a reviewer that
can author the code it reviews has no independence to lose.

---

## ADR-037 — The push is gated; CI configuration is a floor no profile can lower

**Context.** An adversarial review found that the factory's guaranteed output defeats its own security
model. The design states that a run's guaranteed artefact is a pushed workspace branch and that the
sandbox is the boundary, with network deny by default. But on every forge this project supports, a
branch push triggers the repository's CI **using the workflow files on the branch being pushed**, on an
unsandboxed runner, with the repository's secrets.

The attack is short. The agent's prompt contains untrusted tracker text — the design says so itself,
which is why `command()` returns argv rather than a shell string. An injected agent commits a modified
`.github/workflows/*`. Salvage pushes it unconditionally, before any review, because `FR-F7` guarantees
push. CI executes it. Every sandbox control in the design is bypassed by the kernel's own guaranteed
output.

The design's only defence was `.github/**` appearing in a `protectedPaths` **example**, with no
statement of where protected paths are enforced and a requirement stating the push is unconditional. A
guard that exists in an example and not in a mechanism is not a guard.

**Decision.** The push is gated. Between commit and push, the run plane diffs the branch against its
base and refuses the push when the change touches a protected path. A refused push is a **classified
failure that preserves the workspace** — not a silent skip, not a teardown — and raises an attention
row naming the paths.

**CI configuration is a floor, not a profile setting.** `.github/workflows/**`, `.gitlab-ci.yml`,
`.gitlab/**`, `bitbucket-pipelines.yml`, `Jenkinsfile`, `.circleci/**` and their peers are protected on
every profile, and **no profile may unprotect them**. An operator who genuinely wants agent-authored CI
changes turns that on deliberately, per repository, outside the profile mechanism, having read what it
means.

This mirrors the never-suppressed severity floor already in ADR-027: a learned preference may hide many
kinds of finding and may never hide a SECURITY one, because the evidence qualifying a group is itself
manufacturable. The reasoning is identical here — the input that would authorise the change is the
input under suspicion.

**`FR-F4`'s guarantee gains its caveat.** "The guaranteed output is a pushed branch" becomes "…unless
the branch fails the push gate." An unqualified guarantee *is* the vulnerability, because it is the
sentence that made the push unconditional.

**Salvage failure blocks teardown.** The same review found `FR-F7` ordering finalize before destroy
without ever saying what happens when finalize itself fails — an expired token, branch protection, or
the forge's own push-protection rejecting a committed secret. As written, destroy proceeded and the
work was lost, which is precisely the outcome `FR-F7` exists to prevent. A failed salvage preserves the
workspace, classifies the failure, and raises an attention row; the workspace is reclaimed by an
operator action or by expiry, never by the failure path itself.

**Cost, stated honestly.** A gated push means a run can do correct work and still deliver nothing, and
an operator will occasionally see a refusal they consider wrong. That is the right trade: the
alternative is a mechanism whose failure mode is arbitrary code execution on a runner holding
production secrets.

---

## ADR-036 — Repository-supplied configuration may narrow behaviour, never redirect compute or widen authority

**Context.** Three defences already in this codebase turn out to be the same rule, discovered
separately each time. `.codespire` is read from the pull request's **target branch, never the
reviewed commit**, because the head is written by the change under review and rules taken from it
would let a pull request rewrite the reviewer's instructions in the same pull request. Codex CLI —
found during the factory research — ignores `model_provider` and `model_providers` set in a
repository's own config file, in its own documentation's words *"to prevent repositories from
secretly changing the machine's model provider."* And the factory adds two more instances: a
repository-named agent image would decide where the operator's credentials are injected, and an
autonomy label applied by anyone with tracker write would decide what the factory may merge.

Rediscovering the same rule a fourth time by being bitten is the outcome this record exists to
prevent.

**Decision.** State it once, cite it thereafter:

> Repository-supplied configuration may **narrow** behaviour. It may never redirect where compute or
> credentials go, and it may never widen authority.

Concretely, for every setting a repository can influence: a repository may make the reviewer
stricter, exclude a path, lower an autonomy profile, or add text into an already-fenced untrusted
slot. A repository may never select the model endpoint, the container image, the credential, the
runtime, or a profile above the operator's ceiling. Where a repository-facing selection is genuinely
useful — an image for its own toolchain, a profile for its own risk appetite — it selects **from an
operator-defined allowlist**, never by free text.

**Why the fencing defence does not cover this.** Prompt fencing works on untrusted *data*: a ticket
body, a review comment, a rules file. It quotes the input and tells the model not to obey it. None of
that helps for untrusted *control*, because control is not quoted into a prompt — it is read by code
and obeyed. A label naming an autonomy profile is not text the model might be tricked by; it is a
switch. The only defence is a ceiling and an allowlist.

**Consequence.** Every new repository-readable setting is checked against this record before it
ships, and the check is named in its design. It also explains, retroactively, why the target-branch
rule for `.codespire` could not be solved by better fencing: the defence had to live in *where the
rules were read from*, not in *how they were quoted*.

---

## ADR-035 — The platform divides into capability packs; entitlement is one gate and every charge names its capability

**Context.** The factory makes Code Spire large enough that a customer may reasonably want part of
it. Today's module structure splits by *technical seam* — contract, diff, llm, scm-\*, context-\* —
and carries the ADR-021 licence split. That axis does not answer "what did this customer buy",
because one purchasable capability spans several modules, a worker, several UI screens and several
read-model tables.

**Decision.** Two orthogonal axes, both holding at once. Code modules keep splitting by seam and
keep carrying the licence. **Product modules** ("capability packs") split by capability: **Core**
(chassis, not sold alone), **Review**, **Knowledge**, **Build**, **Autonomy**, **Insight**. The
boundaries and their reasoning are in `docs/factory/PACKAGING.md`.

**Build and Autonomy are separate on purpose.** Build is *"I ask, it builds"*; Autonomy is *"it
decides when to work"*. That is a genuine value line, and the second half is the one with the blast
radius, so gating it separately is a safety control that happens also to be a price line.

**Knowledge and Build share connectors and stay separate**, because the difference is rights rather
than transport: a context provider reads an issue, a work source also claims, comments and
transitions it. Authority narrows per pack, enforced at the adapter.

**Two enforcement mechanisms, deliberately not conflated.** A review caught the first draft calling
both of these "one gate", which is a contradiction rather than a summary.

*The entitlement gate* is read at exactly one place — in the saga, beside `SpendGate` and the
priceability check — so that every reason a dispatch was refused reads in one place. It answers "may
this deployment do this at all". A blocked capability produces a first-class refusal
(`entitlement_missing`) with its own status, timeline detail, operator note and attention row,
reaching the UI's status union in the same change. Not a crash, not a silent skip.

*Credential rights* are enforced per adapter. A Knowledge-tier tracker credential can read an issue
and cannot transition it, because the adapter it is handed does not implement transition — not because
a check declined. That is a capability boundary, not a policy check, and it must stay separate: a
policy check can be bypassed by reaching the code beneath it, and an absent method cannot.

The gateway is a third surface and is honest about it: it accepts tracker webhooks regardless of pack,
because refusing at ingress would make an entitlement change look like a broken integration. The
refusal happens at dispatch, where it can be explained.

Scattering the check as `if (hasBuild)` across handlers is refused explicitly. This codebase has
twice paid to learn why one comparison must have one home: `SpendGate` exists so a money comparison
cannot drift between the enforcement site and the attention row, and `ProviderCircuits` exists so
health is decided once per host rather than per call site.

**`llm_charge` gains `capability` and `credential_ref`, now.** Per-module pricing asks exactly one
question — what did this capability cost this deployment this month — and it is unanswerable without
the column. It is **impossible to backfill**: a charge row that did not record its capability cannot
have one inferred later. This is the same lesson as `review_finding` shipping with no backfill, and
the same failure shape as ADR-023's four places where *unknown* silently became *zero*. An unmetered
run still records its capability and its credential, because money is null for it and call counts are
not.

**Placement.** `Entitlements` is a value type in `spire-contract`, because commands carry it across
the wire. **Enforcement lives in the FSL services**, because no Apache-2.0 module may depend on a
service module — the same constraint that kept the LLM circuit breaker out of `spire-llm`. Licence
and entitlement answer different questions and neither substitutes for the other: FSL stops a
competitor reselling the services; entitlement decides what the operator's own deployment switched
on.

---

## ADR-034 — Run events are a second tier; the aggregate's log stays milestone-only

**Context.** One agent run in the observed prior art emitted **858 events** — reasoning, tool calls,
tool results, state transitions. A review, by comparison, produces a handful of domain events. ADR-010
makes the aggregate the single writer of domain events and ADR-011 encrypts payloads that may quote
source. Writing an agent's tool-call trace into that log would multiply event-store volume by three
orders of magnitude, encrypt every line of it, and make replay useless.

**Decision.** Two tiers, with different transports, stores, retention and guarantees.

The **run stream** — reasoning, `tool_use`, `tool_result`, output, state — rides a new topic
`cs.run-events` into a bounded `run_event` table with a short TTL. It exists for the live tail, for
debugging, and for a transcript an operator can read. It is not replayable and nothing derives state
from it.

The **domain tier** is unchanged: `RunStarted`, `RunFinished`, `BranchPushed`, `GateOpened`,
`GateResolved`, `WorkItemCompleted` and their siblings ride `cs.events` into the event store, durable
and replayable. Only milestones are promoted.

**Why the normalized run-event types live in `spire-harness` rather than `spire-contract`.** Most run
events never reach the domain log. Putting the high-volume vocabulary into the contract module would
imply a durability guarantee the tier does not have, and would invite a later change to persist it
"since it is already in the contract".

**Consequence.** `run_event` payloads are Tink-encrypted, because a tool result quotes the
repository — the ADR-011 boundary applies unchanged. The TTL is an operator setting, and a run's
transcript is therefore explicitly ephemeral. An operator who needs a permanent transcript exports it
before expiry; the alternative — permanent retention by default — is a storage bill and a data
exposure nobody asked for.

---

## ADR-033 — Autonomy is a property of the work item, selected by label, bounded by an operator ceiling

**Context.** A single deployment-wide autonomy setting is wrong in both directions: it makes a typo
fix wait for a human, or it lets a change to an authentication path merge without one. The prior art
splits on this — one system gates per campaign, another triggers per label — and neither binds the
two together.

**Decision.** Autonomy is a property of the **work item**. An operator defines named **profiles**;
each profile is a **vector**, assigning every phase (`intake`, `spec`, `plan`, `build`, `verify`,
`deliver`, `review`, `land`) a mode of `auto`, `approve` or `off`, plus caps for runs, steps, wall
clock, spend, call count and protected paths. A work item selects a profile by tracker label.

(Phase order corrected 2026-10-07: the code and ADR-045 have always run `deliver` before `review`,
because the reviewer needs a pushed pull request. This record listed them the other way round.)

Three rules make a label safe to obey.

**The ceiling is operator-owned and does not live in the repository.** Profiles, the ceiling and the
label mapping live in the registry. This follows the distinction this project already drew for
prompts: a per-repository prompt is an operator-owned change to the reviewer's *instructions*, while
`.codespire` is contributor-owned *data* that can only add text into a fenced slot. Autonomy is
instructions with authority attached, so it sits on the operator side.

**A label may only lower.** A label naming a profile above the ceiling is clamped to the ceiling, and
the clamp is recorded as a timeline entry and an attention row. Visibly, always; never silently, and
never upward.

**The labeller must be allowed, and an unattributable label selects nothing.** Anyone with tracker
write can apply a label, so the label is an authorization decision made outside this system's trust
boundary. Without this rule, a drive-by contributor opens an issue, labels it for full autonomy, and
the factory writes and merges their code using the operator's credentials.

Two corrections a review forced, both of which the first draft got wrong:

*The allowlist is per work-source registration, not the SCM author allowlist.* Reusing the SCM
allowlist was wrong on identity: a Jira labeller has a Jira account id and no SCM provider row at all,
so the check would compare across identity spaces. This project has already been bitten by exactly
that class — one workspace name registered on two SCMs cross-wired them until `ReviewProviderResolver`
disambiguated by stored provider type — and reusing SCM identities for tracker actors reintroduces it.

*Attribution must be obtainable, or the rule silently degrades.* A set of label strings carries no
actor. Only a webhook `labeled` event names a sender; a label discovered by polling — a webhook missed
during downtime, a backfill, the first scan of an existing backlog — has no actor unless the adapter
reads the tracker's own audit trail. `WorkSource` therefore exposes label **events with actors**, and a
label whose applier cannot be attributed **selects no profile at all**. Silently falling back to
"webhook-observed labels only" would leave the exact attack this rule exists to stop working through
every label the webhook did not witness.

**Policy is re-resolved at every phase transition, and the profile version is pinned at admission.**
Reading policy once at intake leaves a work item running for hours under a decision that may no longer
hold: a lowered ceiling, a removed label, an edited profile, a second conflicting label, or a tracker
issue transferred to another repository — which changes the identity key the work item is derived from.
ADR-024 had to enforce retirement at **six** paths precisely because no single choke point saw them
all; the same is true here, and a registry read per phase is cheap. Where two profile labels are
present, the **lowest wins**, consistent with "a label may only lower". Editing a profile definition
does not retroactively change an in-flight item: the item carries the version it was admitted under,
and moving it is an explicit re-admission. (Amended 2026-12-25: an admin may raise the numeric limits of an item that
stopped at one without a re-admission; its modes stay. See ADR-045.)

**Gates are durable state, not blocking calls.** An `approve` phase persists a row that appears in the
existing attention panel and is answerable from the dashboard, a tracker comment, or a pull-request
review — three channels, so a human never has to learn a new tool to unblock work. Gates **expire**
into `WorkItemRefused(gate_expired)`, because a plan awaiting approval for a month is dead work
holding a budget reservation. A person pushing to the branch or commenting on the pull request sets
`human_takeover` and suspends automation until an operator resumes: an agent that races a human
produces conflicting commits and a bot arguing with a maintainer in public.

**Every refusal is a first-class terminal state with its own reason**, in the vocabulary shape ADR-025
established — and every one of them reaches the UI's status union, label map, pipeline renderer and
chip filter in the same change. A status the union does not know arrives as runtime JSON and renders
through the default branch, which is the *success* branch, while `tsc` has nothing to check. That has
happened twice here; the second time a refused review rendered as five green segments under "done".

---

## ADR-032 — The agent image is a conformance contract, not a base image

**Context.** The obvious design ships `spire-agent-codex` and tells customers to write
`FROM spire-agent-codex`. A regulated enterprise cannot: it builds from an approved golden base,
mirrors images into its own registry, scans and signs them, and injects its own CA bundle and proxy
configuration. Inheriting from a vendor's image is not available to them.

There is also a second dimension that a single image cannot carry. The sandbox needs the
**repository's own toolchain** — a JDK and Gradle here, a Python environment there — or the agent
cannot run the repository's tests, and a test it cannot run is back-pressure it does not have.

**Decision.** Publish an **image contract** and a conformance command; ship images as reference
implementations that satisfy it. An image must place the harness binary on `PATH` under its declared
name, declare and run as a non-root UID, contain `git` and a POSIX shell, honour `SPIRE_WORKSPACE`,
write the run event stream to the declared descriptor, honour proxy and CA-bundle variables, exit
non-zero only on failure, and contain no credential.

**The contract is split into verified and declared clauses, and `verify` prints which is which.** A
review caught the first draft claiming that `spire agent-image verify <ref>` "boots any image and
passes or fails it against that contract" when three clauses are not boot-verifiable: writing the
event stream is *harness* behaviour needing a real invocation and therefore a credential and a paid
call; "exits non-zero on failure, and only then" is a universal claim a sample cannot establish; and
"contains no credential" is unfalsifiable by scanning. Left as written, `verify` would pass images
that violate the contract — converting *unknown* into *verified*, which is the ADR-023 failure shape
this document set cites everywhere else. Verified clauses are `PATH`, UID, `git` and shell,
`SPIRE_WORKSPACE`, and the proxy and CA variables, all testable against a stub command; the event
stream becomes verifiable when a no-network stub-model mode exists, and until then it is declared.

This follows the house rule that a seam is not done until a gate enforces it, and matches how the
comparable protocols in this space prove an implementation — with a conformance suite, not a grep.
Honest partial coverage is the point: a suite that reports what it did not check is a gate, and one
that implies coverage it lacks is worse than none.

**Shipped images are one base with thin per-harness layers**, not four independent images: four
images means four places to patch a CVE and four entrypoints that drift. This repository already
carries two tech-debt entries named *duplicated with no drift guard*, and two more of the same class
(a per-service authorization guard, and the SCM clients' copied redirect loop). Images are
digest-pinnable, signed and published with an SBOM, because an enterprise mirrors and approves them
before anything else can happen.

**Harnesses are installed into images, never redistributed.** Claude Code publishes no open-source
licence; Codex is Apache-2.0 and pi is MIT and could be shipped, but all four are installed the same
way so that adding a proprietary one later is not a special case. The closest prior art states the
same rule in the same words.

**Image resolution is `per-run > per-repository > harness default > built-in`, and the
per-repository level selects from an operator allowlist** — ADR-036. A repository-chosen image
decides where the operator's credentials are injected; free text there means anyone who can open a
pull request receives the model key, the git token and the CA bundle on startup.

**Sidecar injection is named and deferred.** Injecting the harness into the customer's own image at
run time — the pattern major CI runners use — is the better end state and needs a bundled runtime for
the Node-based harnesses. The contract makes deferring it safe: a customer who needs it today builds
an image that passes the suite.

**Amended 2026-11-14 — the Codex image is published; Claude Code's stays private
([the GHCR design](superpowers/specs/2026-11-14-ghcr-factory-images-design.md)).** The operator hosts Code Spire
on a Kubernetes cluster with the run worker on a Docker host beside it, so every image must come from a registry.
"Never redistributed" is narrowed to what the licences require. `spire-agent-codex` is published publicly on GHCR:
`@openai/codex` is Apache-2.0, and the image carries its notice (`deploy/agent/codex/NOTICE`) beside the recipe's
own Apache-2.0 LICENSE. `spire-agent-claude-code` is pushed to a **private** GHCR package for the operator's own
cluster, with no `org.opencontainers.image.source` label so the package is not linked to the public repository: the
CLI is "All rights reserved", under Anthropic's Commercial Terms, which do not address redistribution, and a private
package is the operator's own build in their own registry. Publishing it publicly needs Anthropic's written
permission. The options recorded for wider use later are to keep shipping the recipe (today), to build the image on
first use, or to ask Anthropic. A third harness follows whichever rule its own licence allows; the install-the-same-way
rule above still holds for how an image is built. The publisher, model proxy and egress proxy images are published
beside the services (docker.yml, `:edge` and `:sha-<short>` on master).

**Amended 2026-11-15 — the Claude Code image is published publicly too.** Operator decision: "Publish the Claude Code
agent image on GHCR publicly; if Anthropic asks to remove it, we comply." The private package above could not be
created: on the first master build (docker.yml run 43649996289) its push was denied, because the workflow's
`GITHUB_TOKEN` can create only packages linked to this repository through the `org.opencontainers.image.source`
label, and a package linked to a public repository is created public. `spire-agent-claude-code` therefore now carries
the label like every other image and is public; the anonymous-pull check that guarded its privacy is removed. The CLI
stays "All rights reserved", under Anthropic's Commercial Terms, which say nothing about redistribution; Docker Inc.
publishes `docker/sandbox-templates:claude-code` publicly (Docker Hub,
https://hub.docker.com/layers/docker/sandbox-templates/claude-code/images/sha256-f25e81d33f0129a6a6551d82feaf1bc96a287e63df691ab4162ae360a91e0504,
pointed out by the operator on 2026-11-15). Anthropic has not given permission. If it asks for the image's
removal, the package is deleted and dropped from the `agents` matrix, and the recipe (`deploy/agent/build-claude-code.sh`)
remains. The 2026-11-14 paragraph's private-package reasoning is superseded; the rest of it stands.

**Amended 2026-12-24 (artyomsv/code-spire#634, agent images with a toolchain; built, no image built and no live build yet).** The Codex image
has no JDK, so on a Java repository a step could not compile what it wrote and no check command could run.

- **One published image for each toolchain, not one image with all of them.** The first is `spire-agent-codex-java25`: a stage of the Codex
  Dockerfile, not a second Dockerfile `FROM` the published image, because release.yml builds each image on its own runner, where the
  other one of that version does not exist yet. Gradle and Maven stay out: the repository's wrapper names the version.
- **The operator lists the images, a repository picks a name.** `SPIRE_FACTORY_TOOLCHAIN_IMAGES` is one string, `harness/name=image` entries. A free
  image reference in the dashboard was rejected: whoever could type it would run any image beside the factory's credentials, the reason
  this ADR gives for refusing one from the repository.
- **The name is bound into the preparation**, like the model, so an approval covers it, and each step, retry, fix and check of the
  item uses it. A preparation without one hashes as before, so no open gate changed. A name that is no longer listed refuses the build
  (`toolchain_unconfigured`); the build never falls back to another image. The model list and the exact image are kept for each listed image.
- **Specifications, plans, reviews, replies and manual runs keep the harness's own image.** They are not built from a preparation.
- **A `/fix` runs in the image that the build setup names when it is typed,** because it runs on that setup whole (ADR-040, amended 2026-12-24). A name
  that is no longer listed refuses the fix, in words.
- **One pair of limits for all runs of a worker** (`SPIRE_RUN_AGENT_MEMORY_MIB`, `SPIRE_RUN_AGENT_CPU_MILLIS`; chart `runWorker.runs.limits`). A limit for
  each repository was rejected: the chart must check the quota before any repository is known.
- **No shared package cache.** One would let the output of one repository's build reach another's. Every step and check downloads again.

**Amended 2027-01-01 (artyomsv/code-spire#854, tools for each check; live-proven the same day on local kind and on Docker with tool images made on the PC, in [the acceptance record](factory/CHECK-TOOLS-ACCEPTANCE.md); the tool images were published later that day, and no check has run with them yet).** One image for each toolchain does not scale to a check: a repository can need JDK 17 for one command
and Node for another.

- **A tool is one published layer, and the application puts layers together.** The run worker copies the base and the layers of the picked tools into one image. It runs no
  build, so it needs no builder and no right to start one, and equal tools give the same image.
- **The catalog ships with the release, by digest.** An operator picks names, never an image reference, for the reason above. The plan approval binds the digests.
- **This is for checks only.** The agent still runs in an agent image, and a check with no tools runs in the agent image of its build.
- **The images are saved in a registry that an administrator selects.** Docker can do without one. Kubernetes cannot: the kubelet only pulls.

---

## ADR-031 — Model credentials belong to the operator; API key is the default and only sanctioned mode, subscription auth is operator-owned

**Context.** A factory spends money on every run, under some vendor's terms. Two questions had to be
separated, because conflating them is the easiest mistake in this area: the **harness software
licence** (may we run and ship this program?) and the **model provider terms** (may this credential
run unattended?). `pi`, `opencode`, OpenHands and Goose have only the first — they are empty
harnesses pointed at somebody else's API, so there are no terms of their own to check. Codex CLI and
Claude Code carry both, because each is a vendor's own client for that vendor's own service.

Primary sources, retrieved 2026-09-01 and quoted in full in
`docs/factory/EXECUTION-LAYER.md` §2:

- **Anthropic Consumer Terms** (effective 2025-10-08) list among prohibited uses: *"Except when you
  are accessing our Services via an Anthropic API Key or where we otherwise explicitly permit it, to
  access the Services through automated or non-human means, whether through a bot, script, or
  otherwise."* Enforced server-side since January 2026.
- **Anthropic Commercial Terms** (effective 2025-06-17) contain no automation restriction, and §A.1
  explicitly permits using the Services *"to power products and services Customer makes available to
  its own customers and end users."* §D.4 forbids building a competing service **or reselling the
  Services** except as expressly approved.
- **OpenAI Services Agreement** (effective 2026-01-01) contains no automation clause; the consumer
  Terms of Use prohibit only *"Automatically or programmatically extracting data or Output."*
- **OpenAI Codex documentation:** *"Use API key authentication for programmatic Codex CLI workflows,
  such as CI/CD jobs."*
- **OpenAI Service Terms:** *"Output generated by code generation features of our Services, including
  OpenAI Codex, may be subject to third party licenses, including, without limitation, open source
  licenses."*

No document was found that **affirmatively permits** using a ChatGPT subscription for unattended
automation. It is not prohibited in writing, and OpenAI's own documentation steers to API keys.

**Decision — three parts.**

**Bring-your-own-key, always.** The operator supplies the credential, it is stored in the existing
encrypted registry, and the usage bills to the operator's own agreement with the vendor. This is not
merely a cost preference: Anthropic §D.4 forbids reselling the Services, and any design in which Code
Spire proxied model access would engage that clause. The provider registry already implements this
posture; the factory inherits it rather than inventing a second one.

**API key is the default and the only mode sanctioned in writing by both vendors.** It is what the
`HarnessAdapter` contract assumes, what every arm must support, and the only mode permitted for
Anthropic-backed harnesses, because Anthropic's Consumer Terms prohibit subscription automation
outright.

**Subscription auth is a supported, operator-owned mode for harnesses whose vendor does not prohibit
it** — today that is Codex alone. It is carried because the owner obtained confirmation that this use
is permitted; that confirmation is the operator's, not this research's, and the design does not
assert it is sanctioned. What the design asserts is what was found: no OpenAI document affirmatively
permits it, none prohibits it, and OpenAI's own documentation steers automation to API keys. A
deployment choosing this mode is choosing a position the written record does not settle.

> **Provenance of the subscription decision.** The operator raised the question with **OpenAI
> support** and was told the use is permitted; recorded here **2026-09-01**. The support ticket
> reference and the verbatim wording were not captured at the time, so the operator's own OpenAI
> support history is the artifact to retrieve if the position is ever challenged. This is a
> deployment decision resting on a vendor support answer rather than on published terms — which is a
> normal way to settle a question the terms leave open, and is recorded as such rather than
> presented as documentation.

**What subscription auth requires the design to carry**, and therefore is not "absent" from the
contract: an `auth.json`-shaped credential obtained by an interactive operator login and stored in
the encrypted registry; a refresh path with a named owner, because the token expires and a
concurrent-run refresh race would otherwise invalidate a member mid-flight; `pricing_mode =
UNMETERED` charging; and quota headroom as a gate axis. A subscription is a *person's* credential
being lent to a *service*, and everything above is the cost of that mismatch.

**The mode remains one server-side policy flip from failing everywhere at once.** That is why the
harness is a registry row (ADR-030) and why every arm must also work on an API key: an operator
whose subscription mode is revoked changes a credential, not a product.

**Credentials are pooled, not singular.** A subscription has windowed quota and an API key has rate
limits, so the unit is a pool with per-member state — `available`, `rate_limited(until)`, `rejected`,
`disabled` — rotating **least-recently-exhausted**, never round-robin, because round-robin burns every
window together and takes capacity from full to zero with no warning. A rotated retry is the *same*
logical call and must reuse its charge identity; the ledger already had to distinguish a re-run from
an auto-retry, and rotation is the second kind. Pool exhaustion is a first-class refusal naming when
capacity returns, in the shape of `CAP_REACHED`, not a crash and not a retry storm.

**Consequence, foreseen by ADR-025.** A subscription-authenticated run has no per-token price, so it
charges `pricing_mode = UNMETERED` — an asserted zero, never a coerced one — and the money cap is
inert for it. ADR-025 wrote this down in advance: *"a money-denominated cap will be inert by design
on an `UNMETERED` deployment, so the eventual cap needs a token- or call-count axis regardless of
pricing mode."* The call-count axis becomes the live control, joined by a third: quota headroom.

*Amended 2026-12-02 (operator decision).* The deployment caps (spend and calls) bind API-paid work only: a
harness run on an API key and the plain API review path. A run on a subscription seat is never refused by them
(`RunFunding.fund`), and a charge a seat paid (its `credential_ref` names a `SUBSCRIPTION` pool member) is in neither
axis of the window (`SpendWindow`). An `UNMETERED` API provider still counts on the call axis. Seen live that
day: a seat's zero-cost calls helped fill a 40-call cap and every seat review was refused. A seat's own vendor
limits (quota headroom) are the separate control. A refusal now names its axis: `deployment_call_cap_reached`
or `deployment_spend_cap_reached`.

*Amended 2026-12-22 (operator decision): one API key may pay for reviews and for runs.* Built, not live-proven
([design](superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md)). V52 kept the two apart, because a harness key was given to an
agent with full shell access that works on an untrusted ticket. That reason is gone: since the same day no API key is in
an agent. `SPIRE_RUN_CREDENTIAL_PROXY_MODE` is `ALL` by default, the run's model proxy holds the key, and a run on an API
key without a model proxy is refused, `credential_proxy_required` (ADR-050, amended 2026-12-22). So one pool holds every
API key and the operator enters a key once.
- A key belongs to one provider. A harness run takes a key of its harness's vendor from any switched-on provider of that
  vendor. The order is still least recently exhausted, then least recently used.
- **A harness takes keys only from a provider at the vendor's own address.** A harness always calls the vendor's host. The
  key of a compatible gateway must not be sent to the vendor, nor marked rejected because the vendor does not know it.
- An API key's 429 still rests nothing. A key can have a budget (ADR-023, amended 2026-12-22), and a run that finds
  only keys over budget is refused `key_budget_reached` with the reset date.
- Seats do not change: they have no provider and no budget, and they never pay for the API path.
- What sharing costs: a key that the vendor refuses or limits now affects reviews and runs together. Two keys on one
  provider lessen that.

**Consequence, unforeseen.** OpenAI states in its own terms that generated code may carry third-party
licences. A factory merges such code at volume, so licence provenance is a real pipeline concern
(NFR-F10) rather than a footnote.

**Re-check before shipping each arm.** Terms for automated use changed twice during 2026. Every
finding above carries its retrieval date for exactly that reason.

---

## ADR-030 — Harnesses are driven, not built, and the harness is a runtime registry row

**Context.** The factory needs an agentic tool loop: read, search, edit, run a command, observe,
repeat, with context management and compaction. Code Spire's `LlmProvider` is a single-shot call and
is not that. The build-or-drive question had to be answered before anything else, because it decides
the module structure.

**Decision.** Drive an existing harness behind a `HarnessAdapter` seam. Do not build a tool loop.

**Why.** A survey of open-source harnesses finds the same four tools in all of them — read, search,
edit, bash — which makes the loop look easy, and the same survey measures **20–30 percentage points
of benchmark difference on the same model, attributable to harness quality alone.** The difficulty is
not the loop; it is context management, compaction, tool-result shaping and the thousand small
decisions that separate a working harness from a demonstration. Building that is a second product.

**The harness is a runtime registry selection, not a build-time dependency.** Anthropic's January 2026
restriction landed server-side with no warning. A design that welds one harness into the worker is one
vendor policy change away from a dead product; a registry with several arms survives it. This is the
same reasoning that made SCM and LLM providers registry rows rather than configuration.

**Order: Codex first, pi second.** Codex is Apache-2.0, has a dedicated non-interactive subcommand
emitting newline-delimited JSON with an honest exit code, ships OS-level sandbox modes with network
off by default, reaches any OpenAI-compatible endpoint through `model_providers`, and is the path
OpenAI's own documentation describes for automation. pi is MIT, provider-agnostic through the existing
LLM registry, and the only candidate with a bidirectional session mode — which is what makes **steer**
implementable. Building the second arm is what turns the seam from an assertion into a fact, per the
existing rule that a capability parity supported only by a grep is not done.

**Two contract rules that are not obvious.** `usage()` returning empty means **UNKNOWN, never zero** —
ADR-023 exists because four separate places turned unknown into zero, and a harness whose usage shape
is unrecognised must arrive unpriceable rather than free. And `command()` returns argv, never a shell
string, because a prompt is untrusted text from a tracker.

**Not adopted: the Unified Harness Protocol.** An Apache-2.0 open standard exists covering the same
harnesses, with a versioned specification and a conformance suite. It is an HTTP hop and a
hosted-product-shaped API, where `spire-run-worker` already owns the process directly. `HarnessAdapter`
is shaped so a `UhpHarnessAdapter` is one more arm, for an operator who already runs one — the same
posture as a remote-tracker bridge.

---

## ADR-029 — The factory extends the kernel; a run is a workload beside the review, not a second control plane

**Context.** Extending Code Spire from a reviewer into a software factory admits three shapes. Extend
the existing kernel with one new deployable and new sagas. Build a separate control plane that drives
Code Spire over HTTP — the pattern the closest prior art chose. Or extend `spire-review-worker` to
also run agents.

**Decision.** Extend the kernel. One new deployable, `spire-run-worker`; new deciders and sagas in
the existing orchestrator; factory commands and events on the Kafka bus that already exists, into the
event store that already exists, surfaced in the UI that already exists, charged to the ledger that
already exists.

**Why not a separate control plane.** That prior art chose it because its kernel is deliberately
minimal — its philosophy explicitly restricts core to the run loop and pushes everything reactive
outside. Code Spire's kernel is not minimal in that sense and was never meant to be: it already owns
operator auth and RBAC, an encrypted event store, a priced charge ledger with spend caps, an attention
panel and a dashboard. A separate plane would rebuild all five to gain a decoupling nobody has asked
for, and would then need its own credential, its own database and its own UI.

**Why not the review worker.** Three independent reasons, each sufficient. A run holds tens of
gigabytes of disk and an hour of wall clock, while the review worker is a short ordered blocking
consumer. A run needs a Docker socket or Kubernetes API access, and that privilege must not sit in the
process that posts review comments. And one stalled run must not stall every review — this project has
already paid for that exact failure, when a slow model call outran the SmallRye ack threshold and
stalled a consumer that re-stalled on every restart and needed a manual consumer-group seek to clear.
(It was never dead-lettered; the manual seek was necessary *because* the record never reached
`cs.dlq`.)

**A run cannot inherit the review worker's consumption model either, and the separation is where that
gets designed.** That channel is ordered and blocking with prefetch pinned to 1 and a 900-second
unacknowledged-record ceiling that `LlmTimeoutBudget` refuses to start below. An hour-long run breaks
all three assumptions, and worse, a `CancelRun` keyed to the same aggregate lands on the same partition
and would be consumed only *after* the run it was meant to cancel had finished — a cancel that
structurally cannot cancel. The run worker therefore acknowledges on receipt, uses its `run_claim` row
as the sole idempotency mechanism, and takes cancel and steer over a control path that does not queue
behind execution. Specified in `docs/factory/ARCHITECTURE.md` §5.1.

**The guaranteed output is a pushed workspace branch.** Opening a pull request, updating a tracker,
merging and closing are policy layered on that boundary, not part of the kernel. Adopted from the
prior art, and it is what keeps the run plane free of product decisions.

**The tracker stays the source of truth.** No issues table, no issues UI, no sync. Code Spire stores
only its own run bookkeeping, keyed by `(work source, repository, issue id)`. Every customer already
has a tracker, and owning a second means owning drift, permissions and reconciliation forever.

**Provider neutrality is build-enforced from the first commit.** `spire-arch` today fails the build
when a core module names an SCM or context provider outside a reasoned allowlist; it is extended to
harness, runtime and work-source names **in the same commit as the first seam**, not after the first
leak. The SCM version of that check found three real leaks, one of which was a live defect returning
500 where it should have returned 404.

**The extension is not free, and the design says so rather than claiming "the same terms".** The
existing pattern is a deliberately unanchored substring match, with a comment explaining that anchoring
would miss a name embedded in an identifier such as `githubConfig`. The new names break that mechanism
in both directions: `pi` unanchored matches `spire`, `api` and `pipeline`, so the check would fail the
build on the project's own name, while `docker` and `kubernetes` appear legitimately in
deployment-adjacent core text. The scan therefore gains **per-name match modes** — substring for long
distinctive names, qualified forms only (`harness.pi`, `PiHarness`, `"pi"` as a whole quoted literal)
for short ones — and the reduced sensitivity for short names is recorded as a known limit rather than
pretended away. Switching to an import-graph scan was considered and rejected: the leak class that
motivated a text scan includes string literals, which no import graph can see.

**Deliberately out of scope:** campaign controllers, multi-repository policy execution, learned
routing and replica dispatch. Each is recorded in `docs/factory/ROADMAP.md` with the price of
admission that would schedule it.

---

## ADR-028 — An operator's SCM account is proved by signing in, never asserted or inferred

> **Withdrawn 2026-12-14.** The link had one reader, the My activity page, and that page and Analytics were removed:
> the dashboard answers the questions people ask. The sign-in, its OAuth applications, the People tab and the
> `OperatorOAuth` port went with it. The tables stay, unused, and V141 deletes the OAuth client
> secrets (docs/DATA-MODEL.md). If a later feature needs to know
> which SCM account an operator owns, the reasoning below still holds: prove it, never infer it from a username.

**Context.** ADR-027 shipped per-author analytics with `operator_identity` (V37) as an
admin-managed map from an OIDC subject to an SCM author id, and recorded that it is *"never
inferred"* because a coincidental username match would show one person another person's performance
data with nothing on screen looking wrong. That reasoning holds. What it left unexamined is that the
alternative it chose — an admin asserting the pair — cannot be checked either. It is the same
unverifiable claim with a human attached, and the screen made that worse: both fields were free
text over values the product displays nowhere (an opaque OIDC subject, a stable provider id such as
`3218389` or `557058:ee019d01-…`), so the only way to fill the form was to query the database.

**The bot's token cannot answer this question.** It proves the *bot's* identity. It can confirm a
handle exists; nothing it returns says the human at the browser is that handle, so any design built
on it is a claim anyone could make about anyone.

**Decision.** An operator proves their own account by signing into the platform. `scm_oauth_app`
(V40) holds one OAuth application per platform, client secret Tink-encrypted like every other
credential; a new credential-free SPI port `OperatorOAuth` is implemented by each SCM adapter;
`oauth_connect_state` (V40) binds one attempt to one browser session. The admin form remains, both
ends now picked from recorded values (`operator_seen`, V41), as the repair path — an operator who
has left, an account renamed, a platform with no application configured.

**Identity comes from each adapter's existing `whoami()`, not a second parser.** That is the method
provider registration already uses, so the id stored for an operator is the *same* id the ingress
records as a pull request's author. Anything else matches no rows, and the failure looks exactly
like having done nothing.

**The access token is used once and discarded.** The durable record is a stable public id, so
nothing this flow produces is a credential that could later be stolen. The requested scope is the
account's own profile and nothing more: signing in to prove who you are must not be a reason to hand
this deployment repository access.

**State is stored, not held in memory.** A restart between the redirect and the callback would
otherwise refuse a legitimate return, and a second replica would never have seen it. It is
*consumed* rather than checked, so a replayed callback finds nothing, and it carries the subject it
was issued to — because the attack this exists to stop is a crafted callback URL that links the
sender's account to whoever clicks it, after which the recipient is measured as a different person
and every screen looks normal.

**Two base URLs per application, not one.** For one platform the sign-in host and the API host
genuinely differ, and for another they share a host but not a path. Neither is derivable from the
other on a self-hosted install. Blank means "the platform's own hosted service", filled in by each
adapter rather than stored as a default — a URL the core wrote would be the core naming a provider,
which ADR-020 forbids. The derivation that matters is per-adapter: a self-hosted operator who fills
in only the sign-in URL must be identified against *their* instance, because falling back to the
hosted service would link them to whoever holds that name there, with the sign-in itself having
succeeded.

**Auto-linking on a username match was considered and rejected**, which is the same answer ADR-027
gave and now has a better alternative than a form. The failure is silent, invisible on screen, and
concerns a named person's performance data. A sign-in costs one click and removes the question.

**Consequences.** An admin registers an OAuth application per platform before the flow is available;
until then the interface says so rather than hiding the option, because an operator whose account is
simply not offered has nothing to act on. The redirect address is computed from the request and
shown for copying — it is the one value an admin cannot work out, and registering the wrong one
fails at the platform with a message that names nothing in this product.

---

## ADR-027 — Findings are retained as a queryable projection, and a learned preference filters visibly

> **Amended 2026-12-14.** The Analytics and My activity pages and `/api/analytics` were removed. The projection and
> learned memory stay; the dashboard and the Memory screen read the projection now.

**Context.** P4 was scheduled on the assumption that a corpus of accepted and rejected findings
existed to learn from. Reading the schema against the documents found it did not, in two layers.
`DATA-MODEL.md` had specified `review_finding` — *"persisted for dashboard / analytics / memory"* —
since the beginning, and no migration ever created it; ADR-026 and `V5__code_symbol.sql` both cited
it as an existing precedent for the coordinates-clear/content-encrypted split. And the findings
themselves were being discarded continuously: the persisted domain stream carries
`ReviewOutcomeRecorded(commit, findingsCount, summaryDigest)` — a count and a digest — while the
findings ride inline on integration events under ADR-014's short bus retention, and
`review_status.posted_findings_json` holds one overwritten round. That is ADR-011 working exactly as
designed. Nobody had drawn the consequence.

**Decision.** `review_finding` (V36) is the durable record: one row per finding per round,
coordinates and classification in clear because the table exists to be grouped server-side, message
and suggestion Tink-encrypted because they quote the source under review. Analytics (FR-11) ships
with it. Learned memory (FR-10) proposes preferences an operator approves, and an approved
preference **filters after generation** rather than steering the prompt.

**No backfill, and the corpus therefore starts empty.** A salvage from `posted_findings_json` would
give exactly one unrepresentative round per review with no verdicts — rows that look like history
while being a single snapshot. The same honest shape as ADR-026's symbol index, and it means FR-10
cannot be measured on the day it ships; that is written into the exit criteria rather than
discovered later.

> **Amended 2026-09-01 — half of that premise was wrong, and it was never measured.** An operator
> asked why Analytics read zero on a deployment whose reviews list plainly showed findings, and the
> database answered: **33 reviews, 52 findings, 6 repositories — and verdicts on 14 of them.**
> `reconciliation_json` keeps the ADR-019 verdicts for every review that ran a second round, so "no
> verdicts" described a case that does not exist once a repository has any re-review traffic at all.
> The paragraph above reasoned about the data instead of reading it.
>
> `FindingBackfill` now recovers, once, what the read model still holds: the finding, its severity,
> its location, its repository, whether it was posted, and its verdict where one was reconciled. The
> half of the premise that survived is what it refuses to invent. **Category** stays null — the
> field did not exist, and null already means "the model was not asked". **The round** stays
> `BACKFILL_ROUND` (0, reserved and below the 1 that `recordGenerated` enforces), with
> `verdict_round` null, so these rows never enter *median rounds to fix* — filling both from one
> snapshot would make that tile compute `1.0` forever, confidently, which is the concrete harm the
> original decision was protecting against and the reason it was right to name it.
>
> The lesson is narrower than "backfill after all": an empty screen on a deployment that has plainly
> done work reads as data loss, and the argument for leaving it empty had never been checked against
> a database. Refusing to fabricate history and refusing to show history that exists are different
> decisions, and this one had quietly become the second.

**Analytics ships with the projection, not after it.** It is the only way to tell a correct
projection from a wrong one, because a bad number is visible immediately and a bad row is not —
ADR-023's sequence, where building the ledger and reading it back is what exposed four separate
places that had turned *unknown* into *zero*.

**The filter is deterministic and counted, because a silent mechanism is one this project has twice
paid for.** Prompt injection might produce better findings rather than merely fewer, but nothing can
tell whether the model honoured the instruction, and a finding it silently skipped leaves no trace.
The LLM circuit breaker once recorded a failed future as a success while looking installed, and
ADR-023's `0` meant *unknown*. A filter that records what it removed cannot fail that way: the count
is on the summary comment and the dashboard, the hidden findings are one click away, the rows stay
in the corpus, and revocation takes effect on the next review.

**Three write rules are not the obvious ones**, and each obvious version fails silently.

- *Verdicts do not judge the previous round.* `priorRun` is built from the carried-forward OPEN set
  (V20), which spans every earlier round, so a finding raised in round 1 and fixed in round 4 still
  has its row at round 1. A `round - 1` rule updates round 3, matches nothing, and throws nothing.
  Matching is the newest not-yet-judged row for the location across all rounds, preferring the
  verdict's own thread ref — recency by row order, never id arithmetic (the V26 lesson).
- *Thread-ref attachment is not scoped to a round.* A push between generation and posting appends a
  new `ReviewRequested`, so the current round has already moved and refs would attach to a round that
  generated nothing.
- *Idempotency is delete-then-insert, not a unique key.* A redelivered `ReviewGenerated` re-runs the
  handler inside the `isReviewing` window — the window the V30 double-charge lived in. A unique key
  cannot help: `category` is nullable by design and Postgres treats NULLs as distinct, so it would
  fail on exactly the uncategorized rows, while simultaneously dropping two legitimate findings of
  one category on one line.

**Per-author analytics is self-visible, and its identity link is never inferred.** An operator sees
their own numbers, an admin sees anyone's. That needs `operator_identity` (V37), keyed on
`(oidc_subject, provider_type)` — the platform is not decoration, since the same `providerUserId` on
two SCMs is two unrelated people, the collision this project has been bitten by twice. Matching
usernames automatically is **refused rather than deferred**: a coincidental match shows one person
another person's performance data and nothing in the UI looks wrong. The per-author read is
row-level authorized in code because `@RolesAllowed` cannot express "a viewer may read their own
row", and an unmapped operator is refused, never defaulted. `/api/me` grows a `subject` field
because nothing else lists operators, so an admin would otherwise be asked to type a value nobody
can see.

**Consequences.**

- `Finding` gains a nullable, closed `category`. Closed because free-text categories from a model
  produce a long tail of near-duplicate labels that group nothing, and grouping is the point.
  Nullable because a customized `REVIEW` template (E16) never asks for it; those rows degrade to
  severity-and-path grouping. An unrecognised label parses to **null, not `OTHER`** — `OTHER` is an
  answer the model gave, an unparseable label is unknown, and ADR-023 is the standing lesson.
- Conversation-raised findings and customized-prompt repositories are structurally inert for learned
  memory (no category, and for the former no message either). The Memory screen says so rather than
  showing an empty list that reads as "nothing to learn yet".
- Stale runs are not recorded — this projection sits inside `ifCurrentRun`. `chargeGeneratedCalls`
  deliberately does not, because the money was spent, so a repository's spend can include runs that
  contributed no finding rows and the two lenses will not reconcile exactly.
- The per-repo spend lens inherits `techdebt/spire-orchestrator/3-3`: `llm_charge` keys on a
  `reviewId` carrying no provider, so one workspace name registered on two SCMs sums two unrelated
  repositories. Cited where the figure renders rather than left to be rediscovered.
- No retention on `review_finding` in this milestone; a purge rides with the ADR-024 purge when that
  exists, which now has a second table to cover.
- `projection_checkpoint` remains dead schema. A generic event-log replay would not have recovered
  historical findings anyway, since the log never carried them.

**Rejected.** *Backfilling from `posted_findings_json`* — one unrepresentative round per review.
*Deriving categories from message text* — messages are encrypted, and clusters shift whenever the
model or prompt changes, making a preference unstable for reasons no operator could see. *Extending
`review_thread` instead* — it is per posted thread, so it misses everything never posted, and its
rows alias across rounds, which is what caused the ADR-019 reconciliation defect on GitLab.
*Username-matching for identity.* *A composite per-author quality score* — mostly a function of what
someone was assigned. *Writing findings to the domain event log* — a reversal of ADR-011's
minimize-stored-source posture, needing its own decision.

---

## ADR-026 — The repository knowledge base is derived, structural, and confirmed at citation

**Context.** ROADMAP records P3 as "whole-repo RAG": embeddings, a pluggable vector store, and a
push-triggered incremental indexer, with `ARCHITECTURE.md` §5 offering it as the worked example of a
capability added with zero core change. Reading that plan against the shipped code found the
technique had been named before the need was. P3's own stated exit criterion — *reviews reference
code elsewhere in the repo, not just the diff* — is met by resolving the definitions a diff depends
on, which needs no vector store at all.

**Only similarity search needs the apparatus, and it buys the weakest findings.** Of the four things
whole-repo context could give a reviewer — definitions of what the diff touches, similar code
elsewhere, call-site impact, and inferred conventions — only *similar code elsewhere* is a similarity
problem. Definitions and callers are deterministic lookups; conventions are a one-shot summarization
whose right delivery vehicle is a draft `.codespire` a human merges, not runtime retrieval. Similarity
is also the only one of the four that simultaneously requires stored source, a cold crawl, staleness
management, and embedding spend that has no `call_ref` scheme under ADR-023 and sits outside every
cap ADR-025 built.

**The repository size range rules out any crawl-based design.** Target repositories span roughly ten
files to ten thousand. A crawl cannot complete inside the context aggregator's twenty-second budget
at the large end and is pointless at the small end, so no single crawl-based design serves both.
What survives the whole range is the option whose cost scales with the **diff** rather than the
repository: a three-file pull request is a three-file pull request in either. The small end then
needs no special case — import closure from the diff reaches most of a ten-file repository anyway, so
near-total coverage falls out of the same mechanism, with no size threshold, no second code path, and
no operator-visible cliff where behaviour changes.

**A push-fed index is strictly worse than a review-time one, and breaks an invariant to be so.**
CONTRACT §9 states every topic is keyed by `reviewId` and calls the keying discipline the important
invariant; a push carries no `reviewId`, so `PushReceived` -> `RepositoryIndexDecider` would introduce
the first non-`reviewId` message class in the system. It would also be *less* correct: the index's
only reader is a review, and a review-time refresh keys the index to the exact commit under review,
which a push-fed index cannot guarantee because it can lag the pull request head. The attention panel
faced the same pressure and refused for the same reason — most of what it needed was state, not
events, so each service answered for its own schema over a surface it already had.

**Decision.** The repository knowledge base is built in two rungs, neither of which crawls, embeds,
or consumes `PushReceived`.

1. **Rung 1 stores nothing.** At diff-fetch, `DiffWorker` derives changed paths and the identifiers
   appearing in changed lines. A new Apache-2.0 `spire-context-code` provider resolves those against
   the changed file's own import block — read at the review commit — and contributes
   `ContextItem{kind=CODE_SNIPPET}` through the existing `ContextProvider` SPI. For import-based
   languages the repository already contains a hand-written, compiler-verified dependency graph;
   reading it costs one file fetch and a parse, and is precise rather than probabilistic. Java and
   TypeScript ship first; `LanguageSupport` makes a further language a bean, not a core edit.
2. **Rung 2 stores structure, never content.** `worker.code_symbol` records `(repo, symbol, path,
   role)` for every file a review reads, growing toward the part of the codebase that is actively
   changing. It never crawls, so a ten-thousand-file monorepo never holds most of itself, and that is
   correct rather than a limitation. Rung 2 is gated on rung 1 clearing an evidence bar fixed in
   advance.

   **Outcome (2026-08-29): the bar was not cleared, rung 2 is not authorized, and P3 closed at rung
   1.** The measurement ran on five merged pull requests plus one from the test repository, each
   reviewed twice with only the code-context provider toggled: 10 findings shared, 7 only with
   context, 8 only without — against a noise floor, measured by running the identical arm twice, of
   five differing findings on a pull request where nothing changed. The toggle moved findings no more
   than rerunning the same configuration did.

   **Recorded deliberately: the null is corpus-limited, and does NOT mean the feature was falsified.**
   The runs produced 3 code findings against 15 documentation findings, because this repository's
   large pull requests are majority ADRs, runbooks and plans — and code context can only ever change
   a code finding. There were three, in both arms. A future reader deciding whether to reopen rung 2
   should know the gate established that *this corpus cannot measure it*, not that the retrieved
   definitions failed to help; an ADR that records a verdict without its reason converts a corpus
   limitation into a false fact about the product. Reopening needs a majority-code corpus with
   cross-file dependencies, and the noise-floor run the criterion originally lacked.

   **Reopened and built on operator judgement, 2026-08-29.** Rung 2 ships without the gate having
   been cleared. That is a deliberate override, recorded here rather than left as a contradiction
   between this ADR and the code: the gate is a discipline the operator adopted and may set aside,
   and the reason given was that the feature can be verified on this repository afterwards.

   That reasoning is sounder than the gate's own framing allowed for. Rung 1's value needed an
   operator to judge whether findings improved — subjective, and swamped by model variance at the
   corpus sizes available. Rung 2's core claim is not subjective: `callersOf` either returns
   the files that reference a symbol in this repository or it does not, and confirmation-at-citation
   either drops a stale candidate or it does not. Both are facts, checkable without an LLM. The
   evidence bar for rung 2 is therefore a different instrument from the one rung 1 failed, and this
   ADR should not be read as rung 2 having evaded a test it could have passed.

   What remains genuinely unproven is the downstream claim — that a cited caller makes a review
   better. That is the same question the corpus could not answer for rung 1, and building rung 2 does
   not answer it either.

**The index is a hint, never an answer — and that is what removes the staleness problem.** Nothing is
cited from the table. Candidate paths are re-fetched at the review commit and the reference confirmed
before it becomes a snippet. There is therefore no invalidation pass, no indexed-commit versus
review-commit reconciliation, and no path by which a stale row produces a finding about code that no
longer exists, because every citation was read moments before it was cited. An index that only
narrows the search may be arbitrarily wrong and stay safe; an index that answers the question must be
kept correct forever. Same rows, same table — the difference is entirely in what they are allowed to
authorize. `last_seen_commit` is therefore diagnostic and pruning metadata only, and any read that
compares it against the review commit has reintroduced the design this rejects.

**Structure is stored; content never is, so ADR-011 stands unamended.** ADR-011's no-diff-persistence
decision rests on minimizing stored source as a liability, and a knowledge base is the obvious place
that erodes. It does not here: the table holds identifiers and paths, and snippet text is fetched live
and discarded. Storing them unencrypted is consistent rather than expedient — encrypted columns cannot
be queried server-side, and `review_finding` and `review_thread` already store `path`/`line` in clear
for exactly that reason while their messages are encrypted. Coordinates are queryable; content is
encrypted. The residual is recorded in SECURITY.md rather than left implicit, and it is larger than any
single row suggests: individually a symbol name leaks domain vocabulary, but the table accumulates an
identifier inventory and a file-level dependency map across every repository the deployment reviews —
the shape of the codebase without a line of its source. The trust boundary is the operator's own
Postgres, the one that already holds their findings and paths, and the levers are
`SPIRE_SYMBOL_INDEX_ENABLED=false` (degrades to rung 1, which stores nothing) and the retention window.

**Code context gets its own prompt slot.** `{{context}}` is four thousand tokens shared by tickets,
pages, issues and rules, concatenated in list order and clipped from the tail, so which context
survives is decided by arbitrary ordering. Snippets placed there would be silently truncated away on
precisely the repositories with the richest context — tests green, review normal, the only trace a
`truncated` boolean nobody reads, which is the same silent-success shape as a circuit breaker
recording a failed future as a success. `{{code_context}}` with its own budget makes eviction
impossible rather than unlikely, mirroring `prior_findings`, which has its own slot for the same
reason.

**Consequences.**

- `ARCHITECTURE.md` §5 step 3 is **removed, not deferred**. `PushReceived` stays declared and
  unemitted; no new topic, no non-`reviewId` message class, and no webhook re-registration by
  operators. The section's "zero core change" claim survives for *contribution* and is corrected for
  *acquisition*, which is honestly not free.
- Adding a palette variable changes the built-in default templates, so an operator with a customized
  template silently gets no code context. The mitigation already exists: the default-drift banner
  (V33) is built to surface exactly this, and a test asserts it fires for a template lacking the new
  slot.
- The `SymbolIndex` port is defined in rung 1 although rung 1 never reads it. ADR-021 forbids the
  Apache-2.0 provider depending on the FSL worker that owns the schema, so the port must exist for
  rung 2 to be an addition rather than a refactor — the `BlobStore` arrangement, repeated.
- Code references travel on their own wire field, not the neutral `references` set, and snippets are
  excluded from the aggregator's level-2 reference mining. Otherwise a `PROJ-123` in a code comment is
  fetched as a Jira ticket, and hundreds of identifiers are scanned by every registered provider — a
  set documented as recall-favouring on the grounds that a false candidate costs nothing, which holds
  at ticket-key volume and not at symbol volume.
- **A deliberate, reasoned exception to ADR-011, not an unamended invariant.** Identifiers harvested
  from a diff's changed lines are diff-derived tokens, and they ride the Kafka bus on
  `DiffFetched.codeReferences` — `WorkerPipelineTest.fetchDiffEmitsMetadataOnly` had to be narrowed to
  accommodate them, so this narrows something the guard previously asserted. It is accepted because
  `DiffFetched` already carries `repoRules` — the entire text of the repository's `.codespire` file,
  whenever one exists — so the bus already carries whole-file content by design; a set of identifiers,
  by contrast, cannot reconstruct a diff. The line the rung 2 schema itself holds — structure stored,
  content never — is unaffected and needs no exception of its own.
- Partial recall must be worded as partial. A finding claiming "all three callers" when twelve exist
  is fabrication, so snippets carry "known callers" framing and the prompt forbids claiming
  exhaustiveness over a handed set.
- **Every rung-2 loop is bounded, and each bound costs recall only.** Citations (3), index reads per
  review (8), confirmation fetches per review (20), rows per file per role, files recorded per review
  (100), and a per-review wall-clock deadline shared with the fetch phase. The three that matter most
  are the least obvious: the confirmation budget bounds the work *between* an index read and a citation,
  which neither of the other two touches — a common identifier could otherwise spend one content GET per
  candidate against the SCM rate limit every adapter shares; the per-review file cap is what makes the
  per-file row cap mean anything, since a thousand-file pull request would otherwise write the per-file
  cap a thousand times in one pass; and caller snippets are trimmed against the same `MAX_SNIPPETS`
  total as definitions, because that number is derived from the `{{code_context}}` slot's token budget
  and appending to a full list overflows the very slot the cap exists to protect — silently, by
  tail-clipping, dropping the callers just appended.
- **A confirmed caller is re-recorded.** The write phase can only record what has been fetched by the
  time it runs, which never includes a caller — a caller is fetched *to confirm it*, afterwards. So the
  rows this feature depends on most, the ones a review has just proved still correct, kept the timestamp
  of whichever review first saw them and were the first the retention sweep deleted.
- **`SPIRE_SYMBOL_INDEX_ENABLED` turns rung 2 off without turning code context off.** Off passes a null
  index, which is rung 1 exactly and already tested — this is the feature's first persistent store, it
  is unencrypted by necessity, and it shipped on an override rather than the gate, so an operator needs
  a lever short of redeploying.
- If similarity search is ever wanted, it becomes a column on `code_symbol` rather than a new
  subsystem.

**Rejected.** *Embeddings and a vector store now* — the technique the roadmap named, deferred until a
consistency-gap class of miss is demonstrated that definitions and callers do not cover. *Resolving
the Qdrant-versus-pgvector contradiction* between ROADMAP and DATA-MODEL — this design needs neither,
so the contradiction is marked unresolved rather than settled by a decision nothing yet depends on; if
similarity is ever scheduled, pgvector wins on the one-Postgres grounds ADR-011 already states. *A
size threshold* switching between derived and persistent modes — two code paths, two failure modes,
and a cliff an operator can see. *Trusting the index* — every design in this space is fragile at
exactly the point it lets a stored row speak for current code.

---

## ADR-025 — Spend caps refuse before the call, and a refused review is `refused`, not `failed`

**Context.** ADR-023 rebuilt LLM cost as a priced charge-line ledger precisely so that a fleet spend
cap could be built on numbers that mean something. Nothing then read that ledger back. The bounds
that did exist sound aggregate and are not: `maxTokens` caps one call's output, `SPIRE_REVIEW_MAX_ATTEMPTS`
is the ADR-016 auto-retry budget rather than a spend budget, the conversation turn cap is per
**thread**, and the diff token clip truncates a huge pull request instead of declining it. So a
deployment could spend without limit, and "this diff is too large to be worth reviewing" was a
judgement nobody was allowed to make.

**The unbounded path was the conversation, and the codebase already said so.** `ConversationSaga.planFollowUp`
emitted a paid `AnswerFollowUp` guarded only by `DefaultLlm.isSpendable()` — *can this model be
priced*, a credential question rather than a budget one. Threads cost nothing to open, the turn cap
bounds a single thread, and `CallRefs`' own javadoc states the rest outright: *"the default turn cap
is 4, and an @-mention removes the cap entirely, so the loss was unbounded."* The comment immediately
above that guard records that ADR-023 argued this path safe by construction and that V30 falsified it.
The first draft of this design repeated the same assumption and gated only the `/review` path: it
would have closed the front door and left the window up, in the one file that already explains why not
to.

**Decision.** Three gates, each sitting where its inputs already are, all speaking one refusal
vocabulary — `CapRefusal`, a reason plus a timeline `detail()` and an operator-facing `note()`,
modelled on `DefaultLlm` and deliberately *not* folded into `DefaultLlm.Refusal`, which answers "can
this LLM be used"; merging them would drag budget policy into credential resolution, two concerns that
change for different reasons.

| Gate | Site | Refuses on |
|---|---|---|
| Diff size | `ResultSaga`, on `DiffFetched` | changed files / diff bytes |
| Pre-spend | `ResultSaga`, before `GenerateReview` | window spend / call count |
| Conversation | `ConversationSaga.planFollowUp` | window spend / call count |

The diff gate has to be on `DiffFetched`: `changedFiles`, `sizeBytes` and `truncated` live on that
event and **nowhere afterwards**, so checking later would need new wire fields or new columns — and it
would first run the whole context fan-out (per-issue API calls, a bounded 20-second wait, an encrypted
blob write) only to discard the result. The conversation gate sits **after** the @-mention override
rather than beside it: the override must keep bypassing the *turn* cap and must not also bypass the
*spend* cap, since that combination is what made the path unbounded. It also sits after the free
`NotifyTurnCap`, which buys nothing and whose silence this project has already paid for once.

Limits live in `app_setting`, surfaced under Settings → General. **Every limit is optional, and unset
means unlimited** — a deployment that configures nothing behaves exactly as it does today. A non-null
default would silently change a running deployment's behaviour on upgrade, which is the mistake V30
made by leaving legacy models rateless and still the most operator-visible consequence of ADR-023. An
unparseable stored value reads as unset for the same reason, failing open: a deployment that silently
stops reviewing looks like an outage, while a wrong-looking field in Settings looks like exactly what
it is. The window is the one setting with an effective default (a day), because a rolling window with
no length is not a weaker cap but a meaningless one.

**A refused review reaches a terminal state, and that state is `refused`.** The pre-spend refusal
these gates are modelled on (`skipUnspendable`) writes a note and nothing else, so the review sits in
`reviewing` until `REVIEW_STUCK` fires blaming *"a webhook delivery path or a worker"* —
`AttentionQueries`' own javadoc records this — and, since ADR-024's archive guard refuses any row
still `reviewing`, such a review cannot even be cleared. That is tolerable for `MODEL_NOT_PRICEABLE`,
a configuration error an operator fixes once. It is unacceptable for a cap that refuses **routinely
and by design**. So `ResultSaga.refuse` mirrors `onReviewFailed`'s terminal shape: clear the scheduled
retry, record the timeline line, set status and note, and drive the aggregate terminal with
`RecordFailure(retryable=false)`. `setError` is deliberately not called — there is no provider or
worker error, and populating it would make the detail page show an infrastructure fault for a policy
decision.

`refused` rather than `failed` because status is load-bearing: the archive guard, the attention
queries and the reviews-list filters all key on it. Filing a deliberate refusal as an infrastructure
failure would put it in the same bucket as a genuine outage and make every routine refusal raise a
`REVIEW_FAILED` row telling the operator to re-run it. This is the same split that took `pr_state` out
of `status` — a merged PR and a passed review are different facts one badge could not carry, and so
are a refusal and a failure.

**And a projection was quietly overwriting it.** `refuse` routes through `RecordFailure` →
`ReviewFailedTerminally`, and `DomainEventSink` projected that event as `status = 'failed'`
unconditionally — relabelling the refusal one Kafka round trip after the saga wrote it, while the note
stayed correct. The aggregate deliberately keeps **one** terminal-failure event; a second would change
the wire contract for a distinction only the read model draws. `refused` is therefore a read-model
*refinement* of `ReviewFailedTerminally`, and `projectTerminalFailure` declines to coarsen it
(`WHERE … lower(status) <> 'refused'`). Worth recording because of how the defect presents: every
saga-level test passed, since only a test reading the status *after* the event round trip can see it
at all.

**Every cap carries a call axis, not only money.** ADR-023 established that a money-denominated cap is
**inert by design on an `UNMETERED` deployment**, where every charge is a legitimate asserted zero and
`SUM(cost_millicents)` never approaches a positive limit. `SpendWindow` therefore reports two figures
over the window: `SUM(cost_millicents)` and `COUNT(DISTINCT call_ref)` — one per *LLM call*, so a
review, its reconcile and each follow-up count separately, which is also what makes the call axis the
thing that genuinely bounds the conversation path. The pair closes the ADR-023 hole exactly: an
`UNKNOWN`-priced row carries a NULL cost that `SUM` skips, and the call count catches it anyway.

**The spend read must NOT filter `archived_at`.** Ten ledger reads beside it do, and every one of them
is right to — they answer *"what does this review's page show"*. This one answers *"what has already
been spent"*, and money spent is not un-spent by a row being tidied away. Copying the filter here
would make archiving a way to hand budget back, so anyone who can clear a review could defeat the cap.
It is called out because the surrounding code establishes the opposite pattern, which makes this the
single most likely way the feature regresses.

**One `SpendGate`, not one comparison per site.** The pre-spend gate, the conversation gate and the
attention row all ask the same question and all get their answer from the same bean. Two copies would
be free to drift — one gaining an axis, one keeping `>` where the other has `>=` — and drift in a
money gate is invisible until it fails to fire. Sharing the decision makes "every site reaches the
same verdict from the same inputs" true by construction rather than by test.

**The cap is soft, and this ADR says so.** Charges are recorded after a call completes, so every
review already in flight passes the pre-spend check before any of their charges land. Overshoot is
bounded by *in-flight reviews × per-review cost* and is not eliminable without a reservation protocol,
which is disproportionate here. Stating it is the point: a cap documented as exact and then observed
to overshoot destroys trust in the number, whereas a cap documented as soft with a bounded overshoot
is simply true.

> **The bound moved on 2026-08-28.** `DEFAULT_MAX_OUTPUT_TOKENS` went 4096 → 16384, because at 4096 a
> reasoning model spent its whole budget thinking and returned nothing on a real diff. That default is
> the fallback for every provider whose operator has not set a per-model `max_tokens`, so the *per-review
> cost* term above rose by up to 4× on the output axis — typically the more expensive one. The cap is no
> less soft than it was and nothing about the mechanism changed, but the number a deployment can
> overshoot by is larger, and a bound stated once and then quietly moved is the failure this ADR
> already warns about. An operator who wants the old ceiling sets `max_tokens` on their LLM provider.

**Rolling window, not a fixed bucket.** A fixed bucket's only advantage is predictability, and it is a
false one. With charge timestamps in the ledger, the earliest instant capacity *can* return is
computable — oldest in-window charge plus the window length — so the attention row can name it
(*"No capacity returns before …"*), which is strictly more precise than *"resets at the top of the
hour"*. The bucket keeps its boundary-gaming weakness (twice the limit across two adjacent buckets) and
buys nothing in exchange.

**That instant is a lower bound, and the row must word it as one.** An earlier draft of this ADR
claimed the *exact* instant capacity returns was computable, and the row said *"Capacity returns at
…"*. It does not follow. Ageing the oldest charge out restores enough capacity only when usage exceeds
the cap by no more than that one charge's contribution: with a call cap of 100 and 300 calls in the
window, the named instant takes usage to 299 and changes nothing; on the money axis a $10 cap with $50
spent and an oldest charge of $0.004 names an instant that recovers 0.04% of the overshoot. The exact
version needs a walk over charges oldest-first, accumulating until the remainder falls under the cap.
The honest wording costs nothing and this ADR already argues the principle two paragraphs above — a cap
documented as exact and then observed to overshoot destroys trust in the number. Neither the test nor
the runbook could catch it: both were written with a cap of 1 and one call in the window, the single
configuration in which the exact claim is true.

Naming that instant needs a second read, so `SpendWindow` gained `oldestChargeAt(Instant)` beyond the
two figures `Usage` carries. It belongs there rather than as a third ad-hoc `llm_charge` query inside
`AttentionQueries`, because one place reading that ledger is the whole point of the type — and it
carries **no `archived_at` filter** for exactly the reason `since` does not: a purged review's money
still occupied the window while it was live, and the instant capacity returns does not move because a
row was tidied away. `Usage` deliberately does not grow a timestamp field; it answers "how much", and
one record answering both would put a value in it that only one caller ever reads.

**The `CAP_REACHED` row is `BLOCKING`, not `WARNING`.** A cap doing exactly what it was told is not a
fault, and the first instinct is to file it below a real problem. That reads severity as blame.
Severity here describes **impact**: while the cap holds, every subsequent paid call is refused at all
three gates, so the operator-visible effect is the same "nothing will run" shape as
`LLM_DEFAULT_MISSING` or `MODEL_NOT_PRICEABLE`, and it should sit beside them rather than below them.
The usual objection to a blocking row — that it nags — does not apply, because this one self-clears
when the window rolls or the limit is raised.

**Consequences.**
- **Refusals are loud, and never posted to the pull request.** Each writes a timeline entry, sets the
  review's note, moves the review to `refused`, and raises a `CAP_REACHED` attention row. Nothing is
  commented at the SCM: the `/review` refusal path already established that replying confirms to a
  prober that the command is wired, and costs an API call per probe.
- **`CAP_REACHED` carries no acknowledgement watermark**, unlike ADR-023's two cost rows. Those
  describe calls already made that no fix can un-make; this describes usage *right now*, so it clears
  by itself when the charges age out of the window or the operator raises the limit — the attention
  panel's contract that fixing the cause removes the row.
- **A refused follow-up does not move the review.** The review may have completed, and declining one
  reply is not a retraction of that outcome; `CapRefusal.note()` opens *"Not reviewed"*, which on a
  reviewed PR is simply false. The conversation gate records the decision on the timeline **and on the
  review's own event log** (`FollowUpRefused`, filed under the conversation root) and leaves status and
  note alone — the one gate that deliberately does not call `refuse(...)`. The persisted event is not
  optional decoration: the timeline is an in-memory list capped at 500 entries *deployment-wide* and
  lost on restart, so without it the only durable trace of an unanswered reply is the deployment-wide
  `CAP_REACHED` row, which never says which thread went quiet.
- **Refusal text names the measurement, never the configured cap.** `detail()` and `note()` reach three
  surfaces a `spire-viewer` can read — the timeline, the review's note and the attention row — and
  ADR-022's third rule makes configuration admin-only *including its reads*. The measured figure is this
  review's own context and stays; the limit is rendered only by `logDetail()`, for the log, and by
  `GET /api/settings/caps`, which is admin. The precedent is in this repository: ADR-023's review round
  dropped per-token rates from `ReviewDetail` for exactly this reason.
- **Failing open is silent unless it says so.** `SpendWindow.since` answers "allow" when its own ledger
  read fails, which is right — a cap that refuses every review because its query failed is an outage
  that looks like policy. It originally answered `Usage(0, 0)`, making an unreadable ledger
  indistinguishable from an empty one, so the attention panel reported health while nothing was being
  enforced; the plausible trigger is connection-pool exhaustion under load, i.e. the exact burst the cap
  exists to bound. The read now answers `Optional.empty()`, `SpendGate.Decision` carries
  `ledgerUnreadable` beside the verdict, and a `CAP_UNENFORCEABLE` row (WARNING — reviews still run)
  states the condition where the panel promises it will.
- **This branch added a backend status and the dashboard silently mapped it to success.** A fact about
  the seam rather than about the feature, and worth stating because the next status will meet it too:
  `spire-ui`'s `ReviewStatus` is a **compile-time union over runtime JSON**, so `tsc` checks the literal
  set while the value arrives unvalidated from this service. `refused` therefore could not break the UI
  build, could not fail a test, and fell through each consumer's default branch — which for the progress
  bar meant five green segments under *"done"*. A refusal presented as a success is worse than the
  silence this ADR's own gates are designed to avoid, because silence at least looks like nothing
  happened. Fixed for `refused`; tracked as a class in `techdebt/spire-ui/3-3-…`, since the same seam
  covers every other union in `api.ts` that mirrors a backend vocabulary. Note that the two vocabularies
  are already known to differ: `ReviewState.Status` holds the aggregate's five values, while the read
  model writes lower-case strings and has grown `superseded`, `observed` and now `refused` on top.
- **A failed ledger read fails open.** `SpendWindow` answers zero usage and logs at ERROR: a cap that
  refuses every review because its own query failed is an outage that looks like policy, while a cap
  that misses a window is a bounded overshoot. When neither limit is configured the read is skipped
  entirely, so unset is a true no-op rather than a query that always answers "allow".
- **The caps are deployment-wide, not per repository.** `llm_charge` carries no `provider_type`, which
  `techdebt/spire-orchestrator/3-3-…` already records; a per-repo spend cap inherits that entry's
  collision — one workspace name registered on two SCMs sharing a budget — and belongs with it.
- **Spec B, the per-repo admission rate limit, is deliberately not built.** It is the only part of the
  feature that needs new storage (a counter table, and the only thing in the design needing pruning),
  so it splits cleanly at the state seam. The spec records what it must carry: two gate sites
  (`IntegrationSaga.onPullRequestEvent` plus `ReviewRerunService.rerun`, which REST reaches directly),
  the gate placed ahead of `lifecycle.handle(RequestReview)` so a refused admission does not start a
  run anyway, a counter keyed on `(provider_type, workspace, slug)`, no re-counting when the retry
  scheduler re-dispatches, no counting of observe-mode registrations, and a decision about a
  first-contact PR that has no `review_status` row for a note to land on.

**Rejected.** Estimating cost before the call — refusing on a *predicted* price needs a token estimate
the system cannot validate, the fabricated-number problem ADR-023 exists to prevent; these gates refuse
on measured history and measured input only. Queuing or deferring a refused review — a backlog would
itself need bounding, and a refused review is refused, not held. Per-actor limits — per-repo bounds
total volume regardless of who, and per-actor isolation is real for multi-tenant but speculative at
three repositories. Reusing `failed` for refusals, and extending `DefaultLlm.Refusal` with the cap
reasons: both covered above, and both amount to letting one field carry two facts.

---

## ADR-024 — Deleting a review archives it; recorded LLM spend is never destroyed

**Context.** `ReviewProjection.deleteReview` was a true hard delete. One transaction removed the review
row, its scoped timeline, the underlying event stream, the worker's idempotency claims, its context
blob — and, as of ADR-023's review round, **its charge ledger**. That last one destroys real, paid
usage: a review deleted for being clutter took its token counts, its model and its cost with it, and no
query could reconstruct them. On the dev deployment a single delete removed four charge lines and
11,454 millicents of genuine spend.

That contradicts the principle ADR-023 was built on. Snapshotting `rate_millicents_per_million` onto
each charge line exists so **a later price edit cannot rewrite history** — reproducibility by
construction rather than by convention. It made cost immune to a *price* change and left the same
history fully exposed to a *different* mechanism: a button whose whole purpose is tidying the list.
A ledger that is authoritative about the past has to survive the housekeeping of the present, and one
that a routine UI action can erase is authoritative only until someone tidies up.

**Decision.** Deleting a review **archives** it. `review_status.archived_at` (migration V32) marks the
review — `NULL` means live — and nothing is deleted: not the timeline, not `event_log`, not the
worker's claims or context blob, and above all not `llm_charge`. `DELETE /api/reviews/{ws}/{slug}/{pr}`
becomes `POST …/archive`, with `POST …/unarchive` to reverse it, because a `DELETE` verb that destroys
nothing misdescribes the operation to every future reader of the API. The reviews list defaults to live
rows, with **Show archived** including archived rows inline, visually marked; an archived review keeps
a fully working detail page.

**This reverses part of ADR-023's own review fix, and that is safe for a structural reason rather than
a judgement call.** The `llm_charge` deletion closed a real defect: `review_id` is
`ReviewIds.reviewId(repo, pr)` — stable per PR, not per run — and `llm_charge.review_id` is plain
`TEXT` with no foreign key, so orphaned rows were not merely unreachable. `costOf` / `listSummaries` /
`latestModelFor` key on `review_id` alone, so a **re-registered PR rendered the deleted run's money and
model as its own**, and the new run's `call_ref` collided with the orphan, discarding a real charge.
Every step of that hazard requires the review row to be **gone**, so the PR can be registered afresh.
Archiving keeps the row, and the archived PR is retired, so there is no second review that could
inherit anything. The hazard is closed by keeping the row rather than by destroying the evidence — the
same outcome, reached without paying for it in history.

**The clean slate the deletion defended was never complete anyway.** `review_thread` is deleted
nowhere in the codebase, so a re-registered PR already inherited stale thread rows. This is worth
recording rather than quietly relying on, because it changes how much the old behaviour could be
trusted: the property being protected did not hold before this ADR either, so choosing retention over
it gives up less than the argument for deletion implied.

**Retirement is a spend boundary — and specifically NOT what makes retention safe.** An archived PR is
retired: no push, `/command`, reply, close, re-run or scheduled retry starts work on it again. The
first draft of this design justified retirement as the thing that keeps the retained ledger honest, and
that reasoning was **false**. With nothing deleted, a resurrected PR's old charges are genuinely its
own history, and `ReviewRuns.currentRun` — which counts `ReviewRequested` rows in the review's own
retained `event_log` — stays correct across a resurrection. Retention needs no retirement at all.

The correction is recorded rather than silently replaced because the false reason would have collapsed
under the first person who checked it, and it would have taken the decision down with it: a reader who
disproves the stated rationale reasonably concludes the behaviour is unnecessary and removes it. The
real reason is narrower and holds: **an author pushing a commit must not silently re-bill an operator
who archived the review to be done with it.** Retirement is a cost control, and the gate belongs where
money is spent. It also keeps `review_status`'s `PRIMARY KEY (review_id)` intact, since a per-run
review identity would mean changing the aggregate stream id — an event-store contract.

Six paths enforce it, because no single choke point sees them all: four integration events
(`AuthorReplied`, `ManualCommandReceived`, `PullRequestEventReceived`, `PullRequestClosed`) in
`IntegrationSaga`, plus `ReviewRerunService` and `ManualRegisterResource`, which are REST and never
reach the saga. `PullRequestClosed` is the one that would otherwise pass unnoticed: it writes
`pr_state`, so without it an archived review's badge would still move on the next merge.

**Charges are stamped at purge, not at archive.** `llm_charge.archived_at` exists, and every ledger
read filters it, but **archiving never writes it** — only a future purge will, in the same transaction
that hard-deletes the review row. Stamping at archive was the first draft and was self-defeating: the
per-review cost reads are keyed by `review_id` alone and are *the same reads that serve the archived
review's own detail page* (`loadDetail` → `chargeLines(reviewId)` + `costOf(reviewId)`) and its
Show-archived list row. Filtering them would have shown an archived review a cost of zero and no model
— contradicting the entire purpose of retaining the data, in the one place an operator would go to look
at it. Stamping at purge gives every property wanted at once: an archived review keeps its own cost
visible, a purged review's orphans stay off the PR that later inherits its `review_id`, and statistics
ignore the filter and see everything ever spent.

**Archived is a third dimension, not a status value.** `review_status` already carries two orthogonal
facts: `status` (the run's outcome — `completed`, `failed`) and `pr_state` (`OPEN`/`MERGED`/`CLOSED`),
split apart in July 2026 because a merged PR and a passed review are different facts one badge could
not carry. Archival is a third, and overwriting `status` with it would destroy whether the run
completed or failed — precisely the statistic the data is being retained for. An archived review still
reports the outcome and the finding count it had at the moment it was archived.

**Consequences.**
- **Archiving a running review is refused** (`ArchiveOutcome.STILL_RUNNING`). `ResultSaga.ifCurrentRun`
  guards on commit alone, so an in-flight worker's results would still write status, findings and
  charges to a row this ADR promises is frozen — and those late charges would carry a `NULL`
  `archived_at` into a purge, becoming exactly the orphan the column exists to prevent.
- **`archiveReview` returns a four-valued enum, not a boolean.** The `UPDATE`'s `WHERE` matches zero
  rows for all three failure cases, so a boolean could not tell "no such review" from "already
  archived" from "still running", and each needs a different answer to the operator (404 / 409 / 409
  with distinct text).
- **Retirement is answered, not silent.** An inbound reply, `/command` or PR update on an archived
  review posts a one-time notice (`NotifyArchived` → `ArchivedNotified`, fixed text, no LLM
  credential). A close gates without notifying: it is not a human asking a question, and the notice
  fires once *ever*, so spending it there would leave whoever later asks a real question with silence.
  This project already learned once, from the conversation turn cap, that an unexplained non-response
  reads as a lost webhook.
- **Once per review means a second person replying in a *different* thread gets silence.**
  `NotifyTurnCap` made the opposite call — one claim per thread — for exactly that reason. Chosen
  deliberately here, and recorded so the trade-off is visible if it proves wrong in use.
- **The purge itself is not built.** `llm_charge.archived_at` and the ten filtered ledger reads are its
  groundwork, landed now because the day the purge is written is the day a re-registered PR starts
  reporting a dead review's money as its own. When it is built it must stamp the charges in the same
  transaction that deletes the review row.
- **Already hard-deleted reviews are not backfilled.** Their rows are gone.

**Rejected.** A parallel archive schema — every future migration would have to mirror into it or drift
silently, "all reviews ever" would become a `UNION`, and `event_log` is the append-only source of truth
`JdbcEventStore.load` rehydrates aggregates from, so relocating its rows mutates the event store rather
than archiving a projection. A read-only `live_review` view — archived reviews must be visible in the
same table behind a toggle, which a permanently-excluding view fights. Unarchive by manual SQL: since
reversing an archive is one `UPDATE` (no charge rows need unstamping, per the stamp-at-purge decision),
the alternative was never "no unarchive" but "unarchive as database surgery".

---

## ADR-023 — LLM cost is a charge-line ledger with snapshotted rates, and zero is a category

**Context.** The pre-existing accounting turned *unknown* into *zero* in four places, each individually
defensible: a blank price field defaulted to `0` in the UI, a `0` rate passed REST validation (which
rejected only negatives), a registry coercion turned a missing rate into `0L`, and a `SQLException`
during pricing lookup answered `0L` rather than propagating. None of the four was a bug in isolation —
each layer's own logic was correct for what it alone could see. The result was a stored cost that could
mean "this call was free," "the operator forgot to enter a price," or "the database blipped for a
second," with nothing in the row to tell those apart. A fleet spend cap built on that ledger would
install cleanly, look correct, and never fire for exactly the calls it exists to stop — the same failure
shape as the LLM circuit breaker once recording a failed future as a success (debt wave 2): a control
that is present, inert and trusted. Fixing the accounting had to come before the caps, not alongside them.

**Decision.** Cost becomes a **charge-line ledger** (`llm_charge`, migration V30): one row per token
type per call, priced at the rate in force when the call happened, with a `pricing_mode` of `METERED`,
`UNMETERED` or `UNKNOWN` recorded on the row itself rather than inferred from the number.

**Why the rate travels with the charge instead of being re-derived from a catalog.** The alternative —
keep prices in `llm_model`/`llm_model_rate` and join on `priced_at` — was considered and rejected as a
**temporal price catalog**. It makes every statistics read an interval join, it leaves "what did we
actually charge" contingent on the catalog's integrity forever (a later `DELETE` or a bad backfill
silently rewrites history), and it does not even solve the case it exists for: an operator who enters a
price *today* still has no recorded price for *yesterday*'s calls, because nothing wrote one at the time.
Snapshotting `rate_millicents_per_million` onto the charge line at write time makes every figure
reproducible as `tokens × rate ÷ 1e6` **by construction**, not by convention — a later price edit is
structurally invisible to history rather than merely discouraged from touching it.

That rate is stored, not served. A review's charge-line payload is viewer-readable and a rate is
operator-entered configuration, which ADR-022 makes admin-only *including its reads*; carrying it on the
review view put one value on both sides of that rule, and `CACHED_INPUT`/`CACHE_WRITE`/`REASONING` rates
had no viewer-visible counterpart to be inferred from the way INPUT/OUTPUT did. So reproducibility is a
property of the **ledger row**, not of the page: the review page shows what a call cost and which world
its model is in, and the rate behind it is on the admin-only Models page and in the row itself. It is also
bounded above (`MAX_RATE_MILLICENTS_PER_MILLION`, ~$10,000 per million tokens) — not a pricing policy but
an overflow guard, since `tokens × rate` in `long` millicents wraps into a **negative** cost past roughly
9.2e12, and a negative charge subtracts from every total it lands in while raising none of the attention
rows an unpriced call does. V31 adds the matching `CHECK`.

**Why `pricing_mode` is a category, not a stricter number check.** The blank-becomes-zero defect
survives any single-layer fix, because the layers disagree about what a bare `0` *means* and each is
right about its own slice: the UI's default is a reasonable convenience, the REST layer's "reject
negatives" is a reasonable bound, and the registry's null-coercion is a reasonable fallback for a column
that used to be `NOT NULL`. No amount of tightening the *number* check closes the gap, because both "this
model is free" and "nobody told us the price" arrive as the same `0`. `pricing_mode` removes the
ambiguity at the source: `METERED` requires a rate `> 0` for `INPUT` and `OUTPUT` (the two dimensions
every vendor reports on every call) and rejects `0` outright; `UNMETERED` is the operator's explicit
assertion that inference is free, and carries no rates at all. A model saved without stating which world
it is in cannot exist.

**The token partition, cross-checked per vendor.** `spire-llm`'s `TokenUsageMapper` maps each vendor's
usage object onto a neutral `TokenType` partition (`INPUT`/`CACHED_INPUT`/`CACHE_WRITE`/`OUTPUT`/
`REASONING`), asserting `Σ(per-type tokens) == totalTokenCount()` — arithmetic the vendor computed
independently, which is what makes the check meaningful rather than circular. **The cross-check is
per-vendor, not uniform**, because the vendors disagree about what their own total covers: OpenAI's and
Gemini's cached-token counts are a *subset* of the headline input count and get subtracted out; Anthropic's
cache reads and writes are *additional* line items, and — verified against the LangChain4j builder, which
has no setter for it — **Anthropic's own `totalTokenCount()` is derived as `input + output` and excludes
both cache buckets entirely**. Comparing every bucket against the vendor total, as an earlier draft of
this design did, would have made every *cached* Anthropic call fail reconciliation and degrade to a
single unpriceable `TOTAL` line — the cheap calls being the only calls we could not price, exactly
backwards from what a cost ledger is for. A vendor whose usage is entirely absent or that reports no
tokens still writes one `TOTAL` line at `tokens = 0`, because a call that happened must be countable even
when the vendor reported nothing — `SUM` over zero rows is indistinguishable from a call that never
occurred.

**The priceable-model rule is enforced twice, and neither guard may be collapsed.** Pricing is
**post-hoc**: `ResultSaga` prices a call only after `ReviewGenerated` returns, by which point the LLM
spend has already happened. That ordering is what forces the guards to split across three places instead
of living in one:

- **Config time** (`LlmProviderRegistry.create`/`update`) — a provider naming a model the catalog cannot
  price is refused before it can be saved, so the bad configuration cannot exist. This guard was added
  late, in a follow-up task, after a review observed the rule was enforced only at `LlmProviderResource`
  — its one existing caller — rather than at the invariant's actual boundary. A choreography test that
  registered a provider through the registry directly, bypassing the REST edge, proved the gap live: an
  uncatalogued model reached the pipeline and could only be caught downstream.
- **Pre-spend** (`ResultSaga`, immediately before emitting `GenerateReview`) — because config-time can
  only stop a *save*, not a model an operator deleted or renamed out from under a provider after the
  fact, and because it is the last point at which an unpriceable review can still be **refused** rather
  than merely reported. Skips with a dashboard note, mirroring the existing credential-missing skip.
- **Post-hoc** (`LlmModelPricer.pricingFor`) — the backstop for everything upstream missed: a lookup
  failure, a redelivery racing a mid-flight catalog edit, or (before this task) a rename. Records
  `pricing_mode = 'UNKNOWN'` and raises attention. **Never** fabricates a price, and never fails a review
  whose money is already spent.

Collapsing either of the first two loses something distinct: dropping the registry guard means a caller
that bypasses the one resource that has it — a seeder, an import, a future second write path — can still
create an unpriceable provider; dropping the saga's pre-spend check means the only remaining guard runs
*after* the money is gone, which is reporting, not prevention. The registry guard also does the same
double duty on the **model** side: `LlmModelRegistry.delete` already refused to remove a catalogued model
a provider still names, but `update` had no equivalent — renaming a model orphaned every provider naming
the old value exactly as deleting it would, and was the one path that could still defeat the config-time
guard after it had passed. `update` now refuses a rename while any provider references the current name,
reusing the same in-use count and message as `delete`.

**The conversation path is guarded too, and the argument that it needn't be was wrong.** This ADR
originally held that `ConversationSaga` could emit `AnswerFollowUp` — a paid call — with no priceability
check of its own, because the registry guard makes an unpriceable provider *impossible to create*, and
because a silent pre-spend skip would reintroduce the failure shape the `NotifyTurnCap` notice exists to
remove: the bot going quiet in a thread a human is actively watching. The second half of that still
holds. **The first half is falsified by V30 itself**: the migration leaves every legacy zero-priced model
rateless by writing SQL directly, so the unpriceable state arrives without passing through the registry
guard at all. On an upgraded deployment new reviews were correctly refused while an author replying to a
live thread still made the bot spend — up to the turn cap, or unbounded once it is @-mentioned, which is
deliberately cap-exempt. A transient `SQLException` in `pricingFor` produces the same asymmetry.

So the guard is applied on that path as well, and the answer to "would it go quiet?" is *no*: the skip
records a timeline note naming the model and a dashboard note naming the fix, in the same shape as the
sibling missing-credential skip. It posts nothing into the thread, unlike the turn cap — the turn cap is
a hand-off with nothing further to come, where this is a misconfiguration whose fix makes the next reply
work. And rather than leave the check duplicated at two emit sites, "resolve the default credential" and
"confirm it can be priced" became one answer (`WorkerLlmCredentials.resolveDefault` → `DefaultLlm`): a
caller cannot take the credential without being told, so the *next* emit site is guarded by construction
instead of by remembering. The conversation path still records its cost honestly either way —
`ChargeKind.FOLLOWUP` lines land in the same ledger, priced or `UNKNOWN` like any other call.

**Renaming a catalogued model was the other hole in the original argument**: a rename could orphan a
provider the conversation path was already trusting. It is refused now — the registry guard has to hold
on *both* the provider side and the model side — but it is no longer the only thing standing between an
unpriceable model and a paid follow-up.

**`UNIQUE (call_ref, token_type)` — the double-charge fix.** The method this replaced was an unguarded
`INSERT` with a fresh `UUID` and no uniqueness, protected only by `ResultSaga.ifCurrentRun`'s staleness
check — `isReviewing() && commit == currentCommit`. Between `ReviewGenerated` and `ReviewCompleted` the
review is still reviewing at the same commit, so a redelivered result passed that check and inserted a
second row for a call that happened once. Today that only inflates a dashboard figure; under a spend cap
built on this ledger it would corrupt the control. The constraint makes the illegal state
unrepresentable at the storage layer rather than merely discouraged in the service that writes it.

**Superseded in part by ADR-024.** This ADR's review round also made `deleteReview` clear `llm_charge` alongside the review's other rows,
reasoning that "delete is a true clean slate" so a re-registered PR could not inherit an orphaned run's
money. That reasoning no longer describes the system: **there is no hard delete.** Archiving keeps the
review row, which retires the PR and so removes the second review that could have inherited anything —
closing the same hazard without erasing the ledger this ADR exists to make trustworthy. The
`archived_at` filters on the ledger reads remain, for a purge that does not exist yet.

**What this ADR does not claim.** `ModelUsage` is a Kafka wire type and this branch reshaped it in
place — same name, new components, the money field removed so a worker adapter cannot express a cost
even by accident. The ADR-013 contract-compat snapshot gate stayed green through that change, but **it
did not catch it and could not have**: `ContractSchemaSnapshotTest` renders each record component as
`name: TypeName` and never recurses, so the golden file records `usage:
dev.codespire.contract.review.ModelUsage` and nothing about that type's own shape — reshaping it is
invisible to the gate by construction. The break is safe because `DomainEvent` carries no usage field at
all (verified directly, not assumed) so the event store is untouched, and because in-flight Kafka
messages live under short retention (ADR-014) — **not** because a compatibility check approved it.
Crediting a gate that did not run is the kind of claim a future reader would rely on and shouldn't. Filed
as `techdebt/spire-contract/3-2-contract-snapshot-does-not-recurse-into-nested-wire-types.md`, since the
same blind spot covers every other nested wire type in the contract.

**Consequences.**
- **One legacy dataset, not preserved.** `review_llm_call` is dropped rather than migrated: every `0` in
  it is ambiguous between "was unpriced at the time" and "was free," and the distinguishing information
  was never recorded, so no migration could recover it honestly. `llm_model`'s rates migrate only where
  unambiguous — a rate `> 0` can only have been operator-entered, since the old coercion produced `0` —
  so a model with any zero rate is left without rates and the new guards then treat it as unpriceable.
  **One-time operator action:** any model saved with a zero rate must be given real rates or marked
  `UNMETERED` in Settings → Models before it will run another review. This is the guard working as
  specified, not a regression.
- `review_status.model` / `tokens_in` / `tokens_out` / `cost_millicents` are dropped with no replacement
  column — they were a rollup of the ledger being replaced, and the ledger itself is now the source of
  truth for a review's total, a call's breakdown, or a fleet aggregate, all as the same `SUM` over
  `llm_charge` with a different `WHERE`.
- **Fleet cost/abuse caps** (`docs/ROADMAP.md`, "Explicitly deferred") now have a ledger honest enough to
  build a cap on — see `docs/SECURITY.md` for the consequence that carries forward: a money cap is inert
  by design on an `UNMETERED` deployment, so the caps will need a token- or call-count axis regardless.

**Rejected.** A temporal price catalog (above). A stricter numeric validator in place of `pricing_mode`
(above — no number check distinguishes the two meanings of `0`). Cascading a model rename into every
referencing `llm_provider.model` automatically, instead of refusing the rename: a silent cascade changes
provider configuration the operator did not touch, where refusing and naming the fix leaves the operator
in control of which side moves.

**Amended 2026-12-02: a seat's list cost, beside the charge.** A subscription seat still charges an asserted zero. Its
line now also says `paid_by = 'SUBSCRIPTION'` and carries `list_cost_millicents`: what the same tokens cost on an API
key at the rates known when the line was written (V124). It is shown and never spent: caps, attention rows, work-item
budgets and every real total keep reading `cost_millicents`. Null means no rate is known, never zero.
`SeatListCostBackfill` fills a null list cost once, at orchestrator start, and never reprices a line; the filled price is
that start's rate, not the rate of the day the call ran. `paid_by` is its own column because an unmetered self-hosted
model charges zero too and is not a seat.

**Amended 2026-12-22: a budget for each API key, read from this ledger.** Built, not live-proven
([design](superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md)). A key may have a monthly budget and a reset day (V159). What
it spent is the sum of `cost_millicents` over the lines whose `credential_ref` is the key, since the last reset: midnight
UTC on the reset day, or on the month's last day when the month is shorter. When that sum reaches the budget, the pool
skips the key.
- Nothing is stored about "budget reached": it is read each time. A raised budget or a new period returns the key with no
  other step.
- Archived charges count, as they do for the deployment caps. A line with no known price adds nothing, and the page
  shows how many such calls there are. The deployment call cap still bounds them.
- A key can go over its budget. A charge is written after its call, a run is never cut in the middle, and two calls can
  choose the same key at once. The page shows the real sum.
- A refusal for a budget is not restarted automatically (ADR-016). The reset can be weeks away.
- The budget knows only what this app spent. It does not read the vendor's account, and it does not stop the key there.
- A seat has no budget: its charge is an asserted zero.

---

## ADR-022 — Operator auth is a cookie session per service, not a bearer token

**Context.** SECURITY.md specified the shape years before it was built: *"auth-code + PKCE at the UI;
JWT bearer validated per request against the issuer's JWKS."* That is the modern default, and for a
plain REST API it would be right. Implementing it (D10) surfaced a constraint the original design did
not account for: **the dashboard is not a plain REST API — four of its live surfaces are WebSockets**,
and a browser cannot set an `Authorization` header on a WebSocket handshake. The alternatives are a
credential in a query string (which lands in access logs, and the project forbids it) or the
`Sec-WebSocket-Protocol` smuggle. Cookies, by contrast, are sent on the handshake automatically.

**Decision.** `quarkus.oidc.application-type=hybrid`: a **cookie session** for the browser and its
sockets, **bearer** for everything else. Each of the three services is its own OIDC client with its
own cookie name and its own `cookie-path`, and each service's browser-facing surface was moved under
a prefix of its own — the orchestrator to `/api` (sockets included, at `/api/ws/*`), the gateway to
`/gw`, the worker to `/wk`.

**Why the prefixes are load-bearing, not tidying.** Cookies are scoped by **host + path**, not by
backend. All three services sit behind one browser origin, so while the gateway's API was nested at
`/api/webhook-repos` the browser sent the *orchestrator's* session cookie to the gateway on every
call, and the proxy forwarded it. Per-service encryption secrets do not help: the encrypted cookie
**is** the credential, so a compromised gateway could replay it. Path scoping is what actually stops
the credential arriving. Measured: the session cookie now reaches its own prefix and nothing else.

**What hybrid buys beyond the sockets.** It preserves the bearer half of the original design, so
`curl`, CI and the SMOKE-TEST runbook still authenticate the way SECURITY.md intended. The departure
is therefore narrower than a pure cookie design — the ID token path is added, not substituted.

**Consequences.**
- **CSRF becomes a live concern** where bearer tokens were immune to it. The session cookie is
  `SameSite=Lax` (measured), and no `GET` mutates — verified across all 21 resources.
- **Sessions expire in five minutes** by default, so socket close-and-reconnect is the ordinary path
  rather than an edge case. Both hooks ask *why* a socket closed before retrying; a blind retry
  hammered the identity provider on every routine expiry.
- **A same-origin residual remains.** Path scoping stops a compromised gateway *receiving* the
  orchestrator's credential; it does not stop one that achieves script execution in the shared origin
  from using it. `HttpOnly` prevents reading a cookie, not using it. Recorded in SECURITY.md.
- **Three silent redirects on first load** — one per service — traded for the isolation above.
- The realm must define an **audience mapper per client**, because pinning `token.audience` without
  one fails login outright with `No Audience (aud) claim present`.

**Rejected: terminate auth at the orchestrator and proxy to the others.** `/api/webhook-repos` carries
plaintext webhook secrets on write; proxying them would route those through the one service holding
the master keyset and the event store, destroying the boundary the gateway exists to create.

---

## ADR-021 — Split licensing: Apache-2.0 libraries, FSL-1.1-ALv2 services

**Context.** ADR-006 chose Apache-2.0 before the first commit, for a project with no commercial
intent. Two things have changed. The deployables now contain the actual engineering value — the
event-driven pipeline, ADR-019 reconciliation, the conversation loop, the reconcile/verdict model —
none of which existed when the licence was picked. And a hosted offering is now a stated *possible*
future (PRD §6), which Apache-2.0 gives away in advance to anyone who gets there first.

Two facts made this the cheapest possible moment to decide: every commit is by a single copyright
holder (274/274), so no consent round is needed; and the repo had 0 forks, so nothing of consequence
continues under the old grant. Both properties are perishable — the first ends at the first merged
outside PR, the second at adoption.

**Decision.** License per module rather than per repository:

- **Apache-2.0** — `spire-contract`, `spire-diff`, `spire-encryption`, `spire-scm-*`,
  `spire-context-*`, `spire-llm`, `spire-arch`. The plugin SPI and every reference adapter.
- **FSL-1.1-ALv2** — `spire-gateway`, `spire-orchestrator`, `spire-review-worker`, `spire-ui`.
  The runnable services.

The map and the adopter-facing explanation live in `LICENSING.md`.

**Why FSL rather than BSL 1.1.** Both restrict competing commercial use. BSL's default template
forbids *production* use outright and requires a hand-written Additional Use Grant to re-permit it —
the clause every BSL adopter has had to author, and the one most likely to be got wrong. It also
needs a Change Date stamped per release, four years out, which drifts the moment releases are cut by
hand. FSL is that grant pre-written: production and internal commercial use are named Permitted
Purposes, the Apache-2.0 conversion is granted irrevocably up front at two years, and there is no
per-release bookkeeping. Same protection, half the restriction period, no parameters to misconfigure.

**Why split rather than relicense wholesale.** Design pillar #2 — *add a capability without touching
the core* — is only credible if the thing you extend is genuinely open. Restricting the SPI would
make the plugin promise hollow while protecting nothing a competitor couldn't rewrite in a week: a
Bitbucket HTTP client is not the product. `spire-diff` additionally credits PR-Agent as prior art
(see `NOTICE`), which belongs on a permissive licence on principle. The line is "libraries you
compile against are open; the product you run is not."

**On the tension with ADR-007.** ADR-007 rejected KurrentDB partly because ESLv2 is "explicitly NOT
OSI open source" and hard-depending on it is "a strategic liability and off-putting to contributors."
That objection was about an unavoidable third-party *dependency* whose vendor could tighten terms
later and who gates features behind a paid key. It does not transfer wholesale to licensing our own
code: adopters take no third-party lock-in they cannot see, the surface they extend stays Apache-2.0,
every feature ships in the source with nothing behind a key, and each version converts to Apache-2.0
automatically after two years — ESLv2 offers no such conversion. What *does* carry over is the
contributor-friction cost. That is accepted, and partly bought back by keeping the SPI and all
reference adapters permissive. ADR-007's own decision — Postgres over any source-available engine —
is unchanged.

**Consequences.**
- Code Spire is **source-available, not open source**. Docs, README and PRD say so; claiming
  otherwise would be false.
- Versions published before this change stay Apache-2.0 irrevocably. `v0.1.0-apache` tags the last
  Apache-2.0-only commit of the full tree.
- **No Apache-2.0 module may depend on a service module** — permissive may flow into restrictive,
  never the reverse. The current graph already satisfies this; if a library ever needs something
  from a service, the code moves down into a library.
- Contributions need a sign-off and an explicit relicensing grant (`CONTRIBUTING.md`), or the split
  cannot be maintained later.
- **The name is provisional and the trademark question is therefore deferred, not open.** "Code
  Spire" is a working name; the shipped product may be called something else. Neither licence stops
  a fork from using a name — only a mark does — but registering a mark for a name that will change
  spends money on the wrong asset. Revisit when the name is settled, not before. Nothing in the
  licensing depends on it: the grants run from the copyright holder (a named person), not from the
  project name, so a rename changes branding and not terms. FSL's Trademarks clause reserves the
  name regardless of registration.
- The user-visible name sits in six production literals across four files: `PromptCatalog`'s
  `REVIEW_PERSONA` and `FOLLOWUP_PERSONA`, `ReviewWorker`'s summary header (also asserted in
  `FindingConversation.test.ts`), the bot display name in `FindingConversation.tsx` and `render.tsx`,
  and copy in `PromptsSettings.tsx` — backend *and* UI. Don't spread it further; centralising it into
  one constant is worth doing before a rename rather than during. The internal surface
  (`dev.codespire`, `spire-*`, `SPIRE_*`, docker volumes) is private and need not track a rename.

---

## ADR-020 — No provider-dependent decisions in core, enforced by the build

**Context.** Plugin-first only holds while the shared code makes no provider-dependent
decision, and by the end of the GitLab parity work it no longer did. `CommentsPosted.PostedInline`
carried *both* a comment id and a thread ref with a `threadRefOrCommentId()` accessor, because
GitHub and Bitbucket make a comment its own thread root while GitLab's discussion id differs from
its note's — so "some providers have two ids" had been modelled in the contract, and the core had to
choose which one to use. Keying off the wrong one is exactly what made a GitLab reply
unrecognisable. Two more leaks had accumulated quietly: `ProviderIdentityResolver` branched on
`"bitbucket-cloud".equals(type)` to reach a whoami fallback, and `ManualRegisterResource` caught
`BitbucketApiException` — so a GitHub or GitLab PR that 404'd escaped as a 500 rather than "no such
PR". Each accommodation is individually reasonable; together they make every edit to a shared file a
risk to the other two providers, and the resulting bug appears on one platform, in production.

**Decision.** Core modules (`spire-contract`, `spire-orchestrator`, `spire-review-worker`,
`spire-gateway`) must not name an integration provider — on either plugin axis, the SCM a review runs
on and the context sources it pulls from, since both pose the identical risk. The test is *decisions*,
not vocabulary:

- **Rejected** — branching on a provider, or shared code carrying provider-shaped alternatives it
  must choose between. `threadRefOrCommentId()` was this; so was the `"bitbucket-cloud"` branch.
- **Allowed** — one rule stated in domain terms that every adapter satisfies. "Ownership is keyed by
  the thread a reply arrives under" is satisfied by a comment id on GitHub and a discussion id on
  GitLab, and the core never learns the difference. Where providers genuinely differ in capability,
  the difference becomes a neutral SPI method the adapter overrides —
  `IdentitySource.whoamiOrValidate(workspace)`, where Bitbucket's account-less-token fallback lives
  in the Bitbucket adapter and no caller recognises Bitbucket to get it.
- **Allowed** — the composition roots (`ProviderClients`, `WorkerScmClients`, `PrUrlParsers`), whose
  job *is* selecting an adapter, and `ScmType`, which declares the names. Provider-neutral data may
  carry several attributes (`ScmCredential.botAccountId` + `botUsername`) as long as the *selection*
  happens in a composition root, not in a saga or worker.
- Comments are exempt. A comment cannot make a decision, and recording *why* a neutral design exists
  is knowledge worth keeping.

The rule is enforced, not documented: `spire-arch` fails the build when a core module names a
provider outside an explicit allowlist, each entry carrying its reason. It scans **source text**
rather than bytecode, because the leaks that caused real bugs were string literals
(`"bitbucket-cloud".equals(type)`) that a bytecode rule cannot see. Three guards protect against the
one failure mode nobody would notice — a silent pass: the comment stripper has its own tests, the
scan asserts it reached every core module's sources, and a stale allowlist entry fails so exemptions
cannot quietly become permanent. The scanned tree is a declared Gradle task input, or the check would
report a cached pass after the very change it exists to catch.

**Consequences.** Adding a provider touches its adapter, the composition roots, and nothing else.
A capability difference costs one defaulted SPI method instead of a branch in shared code. The cost
is that a genuine cross-provider difference can no longer be expressed inline where it is noticed —
it has to be pushed to the port or the composition root first, which is the intended friction.

**The check's known limit.** It matches provider *names*, and the costliest leaks carry none. A
follow-up audit along four lenses (id/wire formats, capability assumptions, webhook lifecycle,
contract shape) found six, of which one was a live defect the check passed cleanly: the loc→thread
index chose the current thread for a re-posted finding by comparing thread refs numerically, which
holds for a comment id and not for an opaque discussion id — so ADR-019's reconciliation was inert on
one provider, and the only provider name in the file sat in a comment the scanner strips. Recency is
now the service's own insertion order. The others: the GitLab `position` SHA triple removed from the
contract in favour of a single head commit (the adapter reads the rest itself); `@`-mention syntax
moved from a saga into each ingress, which hands the core a list of mentioned identities; HTTP 406
replaced by `ScmApiException.isDiffTooLarge()`; `CommentSink.updateComment` retargeted from a comment
id to a `ThreadRef`, so one opaque ref serves both questions and the core stops minting thread refs
from comment ids; and the gateway brought into scope. The lesson is that the build check bounds the
blast radius of careless edits but cannot replace review of *semantics* — a provider assumption
stated without naming the provider is invisible to it, and is exactly where the expensive bugs were.

**The context axis.** The same shape existed for context sources: the pipeline called two specific
parsers, and `ticketKeys` + `links` were two source-shaped fields riding through three contract types.
It needed a different mechanism, not just a different port method: extraction runs when the diff is
fetched, *before* any context credential has been brokered, so there is no configured
`ContextProvider` to ask. Hence `ContextReferenceSource` — stateless, credential-free, one
implementation beside each provider — and a single neutral `references` set that each provider narrows
to what it recognises. Adding a context source is now a provider plus an extractor, with no pipeline
edit. `ContextProviderResource` and `ContextKeyValidator` stay exempt on the same grounds as
`ProviderClients`: choosing a provider per type to check or preview it is what a composition root is.

---

## ADR-019 — Re-reviews post deltas, not the full finding set

**Context.** Before this decision, a follow-up commit to an already-reviewed PR triggered the exact
same pipeline as the first review: fetch the full diff, run one review call, post a fresh inline
comment for every finding. Every prior finding got re-raised verbatim (duplicate noise on threads the
author was already discussing), nothing closed automatically when a finding was actually fixed, and
the summary comment piled up as a new post each time instead of reflecting current state.

**Decision.** On a follow-up commit to a PR with a posted prior run, the worker runs **two
claim-guarded LLM calls** instead of one. First, a **reconcile call** (`LLM:reconcile` idempotency
claim) judges each prior finding — prior findings + their best-effort thread transcripts + the
incremental diff since the prior run (new SPI `DiffSource.fetchCompareDiff`, falling back to the full
PR diff when the provider can't compare, e.g. after a force-push) — producing one
`FindingVerdict{RESOLVED|STILL_OPEN|ACKNOWLEDGED|SUPERSEDED}` per finding. Second, the **standard
review call** (`LLM` claim, unchanged prompt) runs with an added "already reported — do not re-report"
exclusion section built from the same prior findings, then a deterministic filter drops any new
finding whose anchor collides with a `STILL_OPEN` verdict (it's already tracked in its own thread).
`PostComments` then acts per verdict: closing verdicts (`RESOLVED`/`ACKNOWLEDGED`/`SUPERSEDED`) try
`CommentSink.resolveThread` first — a human who beat the bot to it (`ALREADY_RESOLVED`) means the
reply is skipped entirely; otherwise (resolved-by-us or `UNSUPPORTED`) a reply always follows.
`STILL_OPEN` never resolves and always replies. Genuinely new findings post fresh inline comments, and
the summary is rewritten **in place** (`CommentSink.updateComment`, falling back to a fresh post if the
old comment vanished or was edited away). Every reply/resolve holds its own `comment_idempotency` claim
(`reply:<threadRef>`, `resolve:<threadRef>` — value `bot`/`human`/`unsupported` — so redelivery repeats
zero external calls).

Prior-run state is **command-carried**, not worker-owned: the orchestrator packs `PriorRun{headCommit,
summaryCommentId, findings}` onto `GenerateReview` from `review_status.posted_findings_json`, a
snapshot stamped at the last `CommentsPosted` behind a **commit-match guard** — the snapshot UPDATE
only applies when the posted run's commit still matches the review's current `commit_sha`, so a stale
or superseded run's `CommentsPosted` (reachable only through the worker's head-re-check race) can't
overwrite a consistent snapshot with mismatched findings. This keeps the single-writer aggregate side
(the orchestrator, which already owns `review_status`) as the sole owner of "what was actually posted,"
and the worker stateless across runs — exactly the shape ADR-015 established for brokered credentials.

**Alternatives rejected:**
- **Worker-local snapshot.** Having the worker persist its own "last posted" table would duplicate the
  orchestrator's read model, invite drift between "what the worker thinks it posted" and what actually
  reached the SCM, and hand the worker write ownership of state that belongs to the read-model owner —
  a schema-purpose violation (ADR-011 schema-per-service is about *ownership*, not just tables).
- **Single combined LLM call.** Asking one call to both reconcile prior findings and generate a fresh
  review multiplexes two different tasks into one prompt: it would require rewriting the
  already-proven review prompt (ADR-002) to also emit verdicts, and one
  malformed section of the response would corrupt both outputs instead of failing independently.
- **Deterministic anchor-only dedup (no LLM).** Comparing old and new anchors can suppress a duplicate
  at the *same* position, but cannot tell a fixed issue from one that merely moved or was reworded —
  no real fix detection, and the heuristic would be throwaway work once genuine reconciliation is built.

**Consequences.**
- Every follow-up review now pays for **two LLM claims** (`LLM:reconcile` + `LLM`) instead of one; both
  are claim-guarded so a redelivered `GenerateReview` never re-spends. A first review (no prior posted
  run — `priorRun` null) is untouched: the exclusion/verdict machinery never engages, and every
  extended wire type defaults empty/null via old-arity convenience constructors.
- Bitbucket Cloud has no thread-resolve API for PR comments — `resolveThread`'s default `UNSUPPORTED`
  degrades it to reply-only, so a closing verdict there gets a reply but the thread stays visibly
  "open" in Bitbucket's UI. GitHub (GraphQL `resolveReviewThread`) and GitLab (discussion `PUT`) get
  real resolution.
- Findings untouched by the follow-up (verdict `UNCHANGED`, with a deterministic path-based downgrade
  of `STILL_OPEN` when the incremental diff is available) stay silent on the SCM — the reviewer only
  speaks in threads the author's changes actually affect.
- A follow-up commit that renames or moves a file is followed, not lost: prior findings are remapped
  through the incremental diff's renames before either LLM call, so the reconcile prompt, the review
  call's exclusion list, and the emitted verdicts all carry the finding's NEW path — closing the gap
  where a rename used to re-report the same issue as "new" at the new path while the stale old-path
  entry sat un-reconciled. The read model's carry-forward baseline likewise takes a matched verdict's
  (fresher) path/line over the prior finding's, so the next round's `PriorRun` also has the new path.

**Baseline carry-forward (refinement).** The initial cut stamped `posted_findings_json` as a verbatim
copy of `findings_json`, which holds only the current round's NEW findings — so a still-open prior
finding dropped out of the baseline after one round and the round after re-discovered it as "new,"
posting a duplicate thread. The fix: `recordOpenFindings` now writes a separate `open_findings_json`
baseline that unions this round's new findings with every prior finding whose verdict is
`STILL_OPEN`/`UNCHANGED` (or has no matching verdict at all — carried rather than dropped, the safer
default), keeping each carried finding's original `threadRef`; `recordPosted` snapshots
`COALESCE(open_findings_json, findings_json)` so the baseline carries forward indefinitely while a
pre-refinement row still falls back to the old behavior. The reconciliation view shown on the
dashboard (`reconciliation_json`) is likewise now a **merge-upsert**, not a wholesale replace: each
round's verdicts overwrite only the matching earlier entry (keyed by `threadRef`, else `loc`), so a
finding resolved in round 1 stays visible (as "resolved") in round 2's view instead of disappearing.

`recordPosted` is no longer `posted_findings_json`'s sole writer. A finding raised via `/finding`
(`addConversationFinding`) amends it too, adding just that one finding to whatever is currently
posted rather than overwriting the column, and only when `last_posted_commit IS NOT NULL` — writing
one for a review that has never been posted would invent a snapshot nothing ever actually posted.
The finding already lives on a real SCM thread the moment it is filed, so it is already "posted" in
every sense that column exists to capture; amending in place (rather than copying
`open_findings_json` over it) keeps `recordPosted`'s own `WHERE commit_sha = ?` guard meaningful —
that guard exists precisely so a superseded run's newer, still-unposted baseline can never get paired
with the previous run's `last_posted_commit`, and a blind copy would have defeated it. Both writers
run inside one locked read-modify-write (`SELECT ... FOR UPDATE`) so a `/finding` and a completing
review round for the same reviewId — handled by different sagas off different Kafka topics — cannot
race and silently drop one writer's update.


**Amended 2026-12-10 — rounds (PR #531, round-aware re-review slice 1).** Re-review rounds are counted. From the
repository's threshold round a new finding off the lines changed since the last reviewed head is listed in the summary
and not posted unless it is a Blocker (before it, Major and above may still be new anywhere). The delta is the compare
within the pull request's own changed lines, and a prior head the forge says is not an ancestor is unreachable. The
model still reads the whole change; slice 2 gives it the delta.

**Amended 2026-12-11 — the delta as model input (PR #535, round-aware re-review slice 2).** From round 2 the review call
and each separate API agent read the change since the last reviewed head, cut to the pull request's files, with a
locked paragraph saying so, but only when the last posted review read the whole change (V136); otherwise, and when the
delta is unknown or empty, the whole change as before. From the round threshold one severity sentence is added.
Reconcile judges each prior finding as written (locked in the RECONCILE suffix).

**Amended 2026-12-11 (round-aware re-review, slice 3).** Declined findings are carried in the prior run (the newest 50)
and never judged again; a new finding that matches one is dropped by the worker and named in the body. A thread a
person resolved is declined in code and left out of the reconcile prompt.

**Amended 2026-12-12 (round-aware re-review, slice 4).** The round count starts again on Re-run as full review (trigger
`rerun_full`) and on a change of the pull request's target branch (`retarget`, seen at the next webhook of the pull
request). The next round is `FULL`: the whole change, no scope bound and always a model call. Open and declined
findings are kept, and the round limit starts again.
---

## ADR-018 — LLM provider registry: in-app, encrypted, brokered per command

**Context.** The LLM was selected at worker boot from env (`SPIRE_LLM_PROVIDER` + `SPIRE_LLM_BASE_URL`/
`API_KEY`/`MODEL`) — one provider per deployment, key on disk, no way to change model without a
restart. The SCM side had already solved the same shape: a DB registry (`scm_provider`) with
Tink-encrypted secrets, resolved at review time and brokered encrypted to the worker per command
(ADR-009 + ADR-015). LLM config should follow it, not diverge.

**Decision.** LLM providers are registered in the app (Settings → LLM), stored in `llm_provider`
(Tink-encrypted `api_key`, AAD bound to the row id), never returned by the API. One row is the global
default (partial unique index). At `GenerateReview` time the orchestrator resolves the default,
packs its config as an `LlmCredential`, encrypts it (AAD `worker-llm-cred:<workspace>` — a distinct
prefix from the SCM cred so ciphertexts can't be swapped), and rides it on the command. The worker
decrypts it and builds the model per command (`WorkerLlmProvider`, mirroring `WorkerScmClients`).
The key is validated on save with a cheap authenticated call to the provider's models list,
SSRF-guarded by the shared `PublicHttpsGuard` (the same guard the SCM whoami uses).

`SPIRE_LLM_*` credential env vars are gone. `spire.llm.provider` survives only as a `stub|registry`
mode flag (dev/test stub), like the SCM `spire.scm.stub` toggle. If no default LLM provider is
registered, `GenerateReview` is skipped with a visible note rather than emitted uncredentialed.

**Providers.** Phase 1 supports OpenAI (via LangChain4j `langchain4j-open-ai`). Anthropic and Gemini
are phase 2 — the credential's `type` selects the builder, so they slot in without a wire change. A
per-SCM-provider LLM override (`scm_provider.llm_provider_id`) is phase 3. Subscription-license
backends (ChatGPT/Codex, Claude Code, Copilot seats) are explicitly out: they are not embeddable APIs
and repurposing them violates ToS — use the native provider APIs, which serve the same models.

**Model catalog + cost (roadmap 11).** A separate `llm_model` catalog holds the selectable models and
their token pricing — millicents (1/100,000 dollar) per 1M tokens, integers as providers quote them.
Prices are operator-entered, never hardcoded: model prices drift, and a stale number would make every
cost estimate silently wrong (same reasoning as the no-fabricated-data rule). A provider's model is
picked from this catalog. When a review completes, the orchestrator prices its real token usage
against the catalog (`cost = (tokensIn·inputPrice + tokensOut·outputPrice) / 1M`) and stores
`review_status.cost_millicents` — the field was collected since S1 but always 0. Cost is computed in
the orchestrator (the registry owner), not brokered to the worker, so pricing stays in one place.

**Per-model parameter profile.** Different models accept different request parameters: classic Chat
Completions models take `max_tokens` + a custom `temperature`, while OpenAI reasoning models (o1/o3/
gpt-5) reject `max_tokens` (they require `max_completion_tokens`) and reject a non-default temperature.
Rather than sniff model names in the worker, each catalog model carries a **profile** the operator
declares (`output_token_param` = MAX_TOKENS | MAX_COMPLETION_TOKENS | NONE, `supports_temperature`,
`reasoning_effort`, and a free-form `extra_params` JSON passed through as OpenAI `customParameters` —
the escape hatch for any future param, so a new knob never needs a code change). The profile lives on
the model (it is intrinsic to the model, not the deployment), defaults to the classic dialect so
existing models are unchanged, and is brokered to the worker on the `LlmCredential` (`ModelParamProfile`)
keyed by model name. The worker builds `OpenAiChatRequestParameters` from it — no dialect is hardcoded.
Correctness note: the params ride via the request; the real `OpenAiChatModel` keeps its defaults as the
OpenAI subtype so the merge preserves these fields on the wire (a bare mock `ChatModel` would drop them,
so the mapping is unit-tested directly).

**Note (2026-10-31): the phase-3 override is delivered per repository, not per SCM provider.** V105 adds
`repository.review_llm_provider_id`; a review and its replies resolve the provider their repository names,
else the global default (`WorkerLlmCredentials.resolveForReview`). A named provider that is switched off
refuses rather than falling back, and one a repository names cannot be deleted. `scm_provider.llm_provider_id`
will not be built. Subscription backends for reviews are being designed in
[the harness reviews design](superpowers/specs/2026-10-30-harness-reviews-design.md).

**Amended (2026-11-20): a provider is a connection; the model is chosen where it is used.** Built on branch
`feat/ai-catalog`, not yet merged or live-proven
([design](superpowers/specs/2026-11-20-llm-provider-without-model-design.md), revision 2). `llm_provider` loses
its `model` (V119). The global default is the default provider plus the default review model, the app setting
`llm.default-model`; a repository names a provider and its `review_llm_model` together, or neither. The default
provider and model change in one request (`PUT /api/llm-providers/{id}/default` with `{ "model" }`); the model
alone changes through `PUT /api/settings/llm-default-model`. A new choice must be a priced model of the
provider's vendor (400 otherwise, naming the reason); at runtime a mismatch from before (a gateway setup) or a
switched-off model still runs, with an attention warning. A default provider with no default model refuses
reviews `NO_DEFAULT_MODEL`. A provider's type is fixed after create. The wire record `LlmCredential` is
unchanged: the orchestrator fills its `model` from the choice.

**Amended (2026-12-22): a provider's keys are in the shared pool.** Built, not live-proven
([design](superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md)). A provider is now a name, a type and a base URL. Its keys are
rows of `harness_credential` with a `provider_id` (V159), the same rows that pay for runs (ADR-031, amended the same
day). `llm_provider.api_key` is emptied at the first start and a later release drops it.
- A review on the API path takes a key of **its** provider, in rotation. The key is chosen once for each review round or
  reply (`review_key_use`), so a round's calls share one key. If the key stops being usable, the next call takes another.
  Each command carries the key's id, and each answer names it (`ModelUsage.paidBy`), so a charge names the key that paid
  and not the key the round uses by then.
- A provider with no usable key ends the review `refused` (`NO_USABLE_KEY`, `KEY_BUDGET_REACHED` or
  `KEY_ADDRESS_CHANGED`). It never falls back
  to another provider: the operator chose who reads the code. If the refusal comes at the verify step, the review is
  already paid for, so it is posted unverified with the reason.
- The review worker does not say that a vendor refused a key. When a review or a separate agent fails, the
  orchestrator checks the key it used, in the background, and marks it rejected only on a 401, the rule of a run. A 403 is
  logged: it can be about the server's address, and the pool is shared. The Check an operator presses marks on both.
- A reply refused for want of a key writes `FollowUpRefused` in its thread and leaves the review's note alone.
- One refused key is one bell row. When no key of its provider can pay, that provider's row is the one; when no key of
  its vendor can pay for a run, the vendor's.
- A key is changed in place, `PUT /api/llm-providers/{providerId}/keys/{keyId}`. A new or added secret comes with `baseUrl`,
  the provider's address as the operator saw it (400 without it). When the provider has another one by now the answer is
  409 and the secret is sent nowhere: another session can move a provider while the form is open. The secret is then
  tested, and is stored only while the provider still has that address (409 otherwise). A secret and its address are
  always read together, for a call and for a check. The id stays, so older runs and charges keep their link. `PUT /api/llm-providers/{id}` refuses an `apiKey`.
- **A stored key belongs to the address it was accepted at, and does not follow its provider to a new one.** The rule is one
  predicate, `UsableKeys`, in every statement that picks or counts a key, so it holds for reviews, a round's own key,
  harness runs and builds. After an address change the keys wait. Setting the address back frees them. A passing Check at
  the address on the operator's card, or a new secret, accepts the new address; a label or a budget does not. The Check
  is refused with 409 when the card is out of date: the provider has another address, or the key was replaced and has
  another `secret_version`. A replaced key keeps its id, so the id does not say which secret the operator meant. A refused Check at a new address does not mark the key rejected: the
  key may still be good at the old one. The background check of a failed review asks nobody about a key that is
  switched off, erased or waiting. Rejected: a hint on the card that asks for a Check. The next review could still send
  the vendor's key to a gateway before anybody read it.
- A provider with a switched-on key cannot be deleted (409, `provider_has_active_keys`).

---

## ADR-017 — Self-loop guard in the orchestrator; bot account id lives only in the registry

**Context.** The bot account id exists for exactly one purpose: the self-loop guard (ADR-013) — don't
re-act on comment events the bot itself authored. It used to be threaded everywhere as config: an env
var (`SPIRE_SCM_BITBUCKET_BOT_ACCOUNT_ID`) read by the gateway, and a `botAccountId` field on
`BitbucketCloudConfig`, `GitHubConfig`, and the brokered `ScmCredential` — fed placeholders (`"unset"`,
`"unused-by-worker"`, `"resolving"`) on every path except the gateway ingress. Once provider registration
learned to resolve the id from the token via `whoami()` (the `IdentitySource` port), there were two
sources of the same fact, and the gateway still needed a hand-set env var because — being internet-facing
and least-privilege (it holds no SCM token) — it cannot call `whoami()` itself.

**Decision.** Make the bot account id a **registry-only** fact and run the self-loop guard where the
registry is readable: the **orchestrator**. `IntegrationSaga` drops bot-authored `ManualCommandReceived` /
`AuthorReplied` events by comparing the event's author (which the ingress already carries) against the
workspace provider's `botAccountId` from the registry (whoami-resolved). The gateway ingress stops
dropping and just forwards, holding no identity. `botAccountId` is removed from `BitbucketCloudConfig`,
`GitHubConfig`, and `ScmCredential`, and `SPIRE_SCM_BITBUCKET_BOT_ACCOUNT_ID` is retired.

**Why here, not the gateway.** The gateway can't `whoami` (no token, by design — the internet-facing
service must stay credential-light). The alternatives were worse: give the gateway the App Password
(breaks least-privilege) or have it fetch the id from the orchestrator at boot (a startup coupling for one
string). The orchestrator already resolves the provider per workspace, so the guard costs it nothing new.

**Consequence.**
- One source of truth: the registry. No env var, no placeholder `botAccountId` scattered across configs.
- The guard now runs downstream, so a bot-authored comment event briefly rides `cs.integration` before
  being dropped (vs. dropped at the edge). It surfaces on the timeline as `SelfLoopDropped` — more
  visible, not less. `/command` + replies are P2, so there is no live behavioural change today.
- The gateway holds only the webhook secret (SECURITY.md updated). When a GitHub ingress lands, its
  self-loop guard is already implemented — the same orchestrator check, no new config.

---

## ADR-016 — Bounded auto-retry as a saga-owned budget, not per-call fault tolerance

**Context.** A retryable failure (transient 5xx / I/O / timeout from the SCM or LLM) left a review
**stalled forever**: workers catch the error and emit `ReviewFailed{retryable=true}` instead of
throwing, and the decider's `RecordFailure` branch only produces `ReviewFailedTerminally` when
`!retryable` — so a retryable failure emitted no domain event, issued no next command, and the aggregate
sat in `REVIEWING` with nothing to advance it. Recovery meant a manual re-push. The roadmap framed the
fix as "SmallRye Fault Tolerance retry budgets" (per a `DiffWorker` TODO).

**Decision.** Implement the budget in the **orchestrator's `ResultSaga`, event-driven and persisted**,
rather than as per-call `@Retry` inside the workers. Before posting, on a retryable `ReviewFailed` with budget left, the
saga bumps a persisted `attempt` counter on the read-model row and **re-emits `FetchDiff`** — restarting
the whole pipeline with a freshly-brokered credential (ADR-015), exactly what a manual re-push does, but
automatic and capped by `spire.review.max-attempts` (default 3). When the budget is spent, the provider
is gone, or the failure is permanent, the saga records `RecordFailure{retryable=false}` so the aggregate
yields `ReviewFailedTerminally` and leaves `REVIEWING`.

**Why saga-level over per-call `@Retry`:**
- **Removes the stall at the actual cause.** The stall is a missing state transition in the orchestrator,
  not a missing wrap around one HTTP call — fixing it where the aggregate lives is the direct fix.
- **Posting has its own retry path (V142, V201).** Once a run reaches posting, its encrypted command
  supplies the inputs. A posting failure carries the run token and uses the same bounded budget. A
  missing or unreadable command ends the attempt with an explanation. Only a new run can generate
  another review. Pause dispatch and drain old commands and results. Upgrade all orchestrators to
  handle `PostProgress` before starting the new review workers. Resume dispatch only when all workers
  send tagged failures. An untagged failure cannot safely be attributed to a run and is ignored.
- **Persisted & crash-safe.** The counter lives in the read model, so the budget survives a worker
  restart; an in-memory `@Retry` loop would reset on every redeploy and couldn't span the pipeline.
- **One retry layer, not two.** Per-call FT nested under a pipeline restart would multiply attempts and
  obscure the true count. A single budget keeps the semantics legible.

**Consequence.**
- No contract change: no new events/commands, `ReviewFailed.attempt` is left informational (the saga
  trusts the persisted counter). New `review_status.attempt` column (V5); `Attempt` on the detail page is
  now live instead of hardcoded `1`. The timeline shows `retry:<phase>`; a transient blip auto-recovers
  without ever showing `failed`.
- The budget is a read-model counter, not a domain fact — a full projection rebuild resets `attempt` to
  1 (a rebuilt-then-failing review simply gets a fresh budget). Accepted: retry budgeting is operational
  metadata, not an invariant of the write model.
- Per-call `@Retry`/`@Timeout` inside a phase (to smooth a single blip without a full pipeline restart)
  remains a possible future refinement layered *under* this budget — not needed to close the stall.

**Amended 2026-12-12 — a failed review restarts by itself ([design](superpowers/specs/2026-12-12-automatic-review-restart-design.md), V139).**
The budget above covers seconds; a lost node or a model outage lasts longer, and the review then waited for a person.
A terminal failure whose cause can go away (`FailureOutlook`, an allowlist) now schedules a restart: a **new round**
admitted by the aggregate (`RestartReview`, trigger `auto-restart`) after the interval of Settings → General,
"Automatic restart" (default 15 minutes, at most 3 for each commit, inside 24 hours). A new round, not another attempt:
the failed round already released its claims, its charges and its run rows, and a person's Re-run works the same way.
The restart is a row of `review_restart` written **before** the aggregate ends, so a crash in between redelivers the
failure and finds the row. It is scheduled only where the saga handles a failure, never from `ReviewFailedTerminally`:
a refusal (a spending cap, a switched-off provider) ends the aggregate with that same event and must never restart.
Not restarted: anything that may have posted comments, a refused credential, a reached limit, a cancelled run, an agent
that ran and failed, out of memory, a blocked egress and a harness run that timed out (`AGENT_TIMEOUT`). Separate agents
with no answer before their deadline are restarted. A wrong guess costs one paid run and the maximum bounds it. A claimed
restart whose round the aggregate never accepted obeys the switch and the settings as they are now; only an accepted
round is finished whatever they say.

**Amended 2026-12-28 — a review the forge refuses for a limit restarts too (artyomsv/code-spire#721).** A posting failure
stayed out because comments may be on the pull request. That does not hold for a refused request: the worker looks for an
earlier post first, and a rate limit answer means that this one left no review. It ends with its own phase
(`post-refused`), so a lost answer or a server error still waits for a person. The cost is a new paid round. It can also
answer again in a thread of an older finding that stays open. One review takes at most 50 comments and the others follow
one by one, so the refusal by size does not come back. Not chosen: to name the others in the body only, which gives them no
thread; and to send the held post again for hours, which would keep the review in progress.

**Changed 2026-12-30 — a refused post is posted again, not reviewed again.** The finished review is kept, so a new paid round is not needed.
Posting waits as the forge asks and tries smaller parts; after the last try the review ends as failed, and an administrator can use
**Retry posting**. `post-refused` no longer reaches the automatic restart.

**Amended 2026-12-31 — one restart for a rejected review prompt.** A manual retry on the same commit
succeeded after the vendor's safety filter rejected a harness review prompt. For `PROMPT_SAFETY_REFUSED`
the saga ends the round at `harness-review` without a quick retry. With failed-review restarts enabled,
it schedules one new round after the configured interval if the series has room under its maximum and
the due time falls within its window. Other restarts count toward that maximum and leave this allowance
available. Review and reconciliation share it for the same review and commit. Scheduling spends it,
even if the restart is cancelled. A manual **Re-run** resets the ordinary series but keeps this limit,
as does returning to a previously reviewed commit. A second refusal needs a person to comment
`/review` or select **Re-run**. The shared run policy and direct API reviews keep their existing rules.

**Amended 2026-12-24 — a person's Re-run starts with every try (artyomsv/code-spire#727).** A Re-run on the same commit kept
the counter of the round before it, so after a review that had used every try, the first temporary fault ended the
Re-run. `markRerunStarted` now sets `attempt` to 1, as a new commit, a revived skip and an automatic restart already
did. The charges do not depend on it: a charge is keyed by the commit and the run number (`CallRefs.reviewSlot`), and an
automatic retry of one run keeps the worker's claims, so it still adds no charge.

---

## ADR-015 — Active-mode worker credentials: KEK to the worker, credentials brokered on the bus

**Context.** In active mode the review worker performs the credential-bearing work — `FetchDiff`,
`GenerateReview` (re-fetch PR + diff), `PostComments` (fetch + post). Until now it read ONE global
SCM credential from `.env` (`WorkerScmProducer`, a startup singleton keyed to nothing). Phase 2 moved
credentials into the encrypted `scm_provider` registry, but only the **orchestrator** (which holds the
Tink KEK, `SPIRE_ENCRYPTION_KEYSET`) can decrypt it. `SECURITY.md`/ADR-013 deliberately kept the KEK
to exactly two holders (orchestrator + UI), with workers "plaintext-only, no KEK". So there was no path
for the worker to obtain a per-workspace credential from the DB registry. Every `ActionCommand` already
carries `RepoRef repo` (hence `workspace`), but no provider identity or secret.

**Decision.** (1) **The worker joins the KEK holder set.** It reads `SPIRE_ENCRYPTION_KEYSET` and gains
an `EncryptionService`. (2) **Credentials are brokered by the orchestrator over the bus, not resolved by the
worker from the DB.** The orchestrator (sole owner of the provider registry) resolves the provider for a
command's workspace, packs a minimal `ScmCredential` (base URL, auth kind, username, secret, bot account
id), encrypts it with the **master KEK** (AAD bound to the workspace), and stamps the opaque base64
ciphertext onto the three credential-bearing commands. The worker decrypts it and builds a per-command
`DiffSource`/`CommentSink`. A command with no credential (stub/observe/dev) falls back to the stub SCM.

To share the cipher, `EncryptionService` moves into a new **`spire-encryption`** module depended on by
orchestrator + worker (Tink stays encapsulated there).

**Why this mechanic (bus-brokered) over the two alternatives the worker-holds-KEK choice allowed:**
- **vs. worker reads `orchestrator.scm_provider` directly:** rejected — a cross-schema read violates
  ADR-011 (schema-per-service) and ADR-008 (microservices), couples the worker to the orchestrator's
  DB, and duplicates the AAD scheme. Bus-brokering keeps the registry single-owned and the worker
  deployment-independent (works if the two ever split to separate databases).
- **vs. plaintext credential on the bus (ADR-014 infra mitigation):** rejected — a live, directly-
  abusable SCM token is materially more dangerous than the source-quote findings ADR-014 accepted on
  disk. Encrypting with the KEK (which the worker now holds anyway) removes cleartext-at-rest for
  credentials at no extra bootstrap secret.
- **vs. a dedicated worker-only key (envelope distinct from the master KEK):** rejected for v1 as
  over-engineering — it would have kept the master-KEK blast radius unchanged, but the operator chose
  to accept the wider radius in exchange for one keyset and simpler key management. Noted as the
  escalation path if the worker's blast radius ever needs narrowing.

**Consequence.**
- **KEK blast radius widens** from two holders to three (orchestrator, UI, worker). A compromised worker
  now holds the master key that also protects the event log + findings at rest. Accepted by the operator
  for v1; `SECURITY.md` updated to state the worker holds the KEK in active mode and why. The narrowing
  path (dedicated worker key) is recorded above.
- The wire contract gains an opaque `scmCredential` field on `FetchDiff`, `GenerateReview`,
  `PostComments`. `ResultSaga` (which emits the latter two) gains provider resolution; if the provider is
  disabled/removed mid-review the command is skipped with a logged note.
- `.env` SCM credentials are retired for the worker's active path; the worker now needs
  `SPIRE_ENCRYPTION_KEYSET` (the gateway still holds only the webhook secret + bot account id).
- The credential rides `cs.commands` encrypted; short retention (ADR-014) still applies.

---

## ADR-014 — Kafka at-rest posture: no app-layer Tink on the bus (v1)

**Context.** Source-quoting review output (`ReviewGenerated.findings[].message/suggestion`,
`FollowUpGenerated.answerText`) rides **inline** on `cs.results` (ADR-011), and Kafka/Redpanda brokers
persist topic messages to disk for the retention window — so this data rests on the broker in a form
the app does not encrypt. Three stated goals collide: (1) ADR-011 findings-inline; (2) the "source
never rests in cleartext" bar; (3) the KEK blast radius (workers are plaintext-only, no KEK). Only two
can hold as written.

**Decision (v1): accept + infrastructure-encrypt.** App-layer Tink is **not** applied to bus payloads.
The broker boundary is covered instead by:
- **Short retention on `cs.results`** (hours, not days — it is a work queue, not the source of truth;
  the durable copies are the encrypted event log, the encrypted `review_finding` table, and the PR
  itself).
- **Broker disk/volume encryption** (LUKS/cloud-disk encryption on Redpanda/Kafka data dirs) — a
  deployment requirement documented for self-hosters.
- Transport stays SASL/mTLS (SECURITY).

This keeps findings small on the bus (ADR-011 intact) and keeps the KEK held by exactly two services
(ADR-013/SECURITY intact), at the cost of scoping the "never rests in cleartext" guarantee to
**application-managed stores** (Postgres, MinIO) — now stated honestly in SECURITY.md.

**Escalation path** if a stricter threat model ever demands app-layer encryption everywhere: move
findings off the bus behind an encrypted blob ref (reversing ADR-011's inline choice) — option noted,
not taken for v1.

---

## ADR-013 — Operational & distributed-systems guards (correctness before scaffolding)

Resolves edge cases the async / at-least-once design creates. Decided defaults:

- **Ignore bot-authored events (self-loop).** `ScmIngress` drops any webhook whose actor ==
  the bot's own `providerUserId`. Without this, the bot's follow-up comment fires
  `comment_created` and it answers itself forever.
- **Comment idempotency (non-idempotent side effect).** Posting a comment is not idempotent, and
  `consumed_event` dedups *consumption*, not the external effect. Implemented semantics (P1): the
  worker CLAIMS `(reviewId, commit, anchorKey)` before posting and stores the comment id after; a
  row **with** a comment id is final proof-of-post (skipped forever, id reused to reconstruct
  `CommentsPosted` on redelivery); a row **without** one is a crashed claim and is **reclaimable**
  — the retry re-posts rather than silently losing the comment (one duplicate possible only in the
  narrow posted-but-not-marked crash window; at-least-once preferred over loss). Stronger
  reconcile-by-listing-bot-comments remains the escalation if that window ever matters.
- **Stale-run pre-check (not just discard).** Before the expensive `GenerateReview` LLM call and
  before `PostComments`, the worker checks the aggregate's current commit; if the run's commit is no
  longer current, it abandons — **no LLM spend, no stale comment on an old commit**.
- **Cancellation.** Only **PR close/merge/decline** (and operator actions) emit `CancelReview{reviewId}`;
  in-flight workers check cooperatively at each stage boundary (best-effort cancel of the LLM call).
  **Supersede does NOT emit `CancelReview`** — it is fully handled by the workers' stale-run pre-check.
  (A supersede-triggered cancel would be a bug: by the time it reached the aggregate, `currentCommit`
  is already the new commit, so the unconditional REVIEWING→CANCELLED row would kill the new run.)
- **PR closed/merged/declined.** `ScmIngress` translates close events → `PullRequestClosed`; a saga
  cancels any in-flight review and halts further stages.
- **Forced re-review.** `RequestReview{force}` bypasses the reviewed-commit idempotency; a human
  `/review` command sets `force=true`.
- **Head-SHA identity & 12-char expansion.** The idempotency/supersede key uses the provider's head
  identifier **as delivered** (Bitbucket's 12-char short hash is a stable, repo-unique prefix). The
  40-char SHA is expanded **only in the worker** when an outbound API needs it (GitHub `commit_id`) —
  never in the gateway, preserving the "ingress returns 202, no processing" rule.
- **Aggregator timer ownership.** Context aggregation for a `reviewId` is owned by the single
  consumer of that `reviewId`'s Kafka partition; the completeness timeout is a **DB-backed scheduled
  sweep** keyed by `reviewId` (survives rebalance/restart), not an in-memory timer.
- **Retry / resilience budgets** (SmallRye Fault Tolerance) per external-call class: SCM read/write
  10s timeout, 3 retries w/ exp backoff + jitter, circuit breaker; LLM 60s timeout, 1 retry then the
  provider-fallback saga (cost-aware — no retry storms on a paid call); context providers time-boxed
  by the 20s aggregator. Budget exhausted → `cs.dlq` + `ReviewFailed`, surfaced on the dashboard with
  a replay action (FR-8) — "in the DLQ" never means silently dropped.
- **Truncated-diff behavior — never silent.** If `Diff.truncated`/`FilePatch.tooLarge`, the summary
  comment states which files / how many lines were not fully reviewed.
- **Cross-service schema compatibility.** `spire-contract` events get round-trip + snapshot tests in
  CI; a compat-gate fails the build on a breaking change lacking an `eventVersion` bump + upcaster.
  A schema registry is considered post-v1.
- **Bitbucket description quirk.** The gateway forwards the webhook's raw description; the worker
  (already calling Bitbucket for the diff) fetches the authoritative PR resource when the rendered
  markdown description is needed — no extra call in the gateway.

LLM-specific threats (prompt injection, output sanitization, untrusted retrieved content) and
cost/abuse caps are in SECURITY.md.

---

## ADR-012 — Provider-neutral SCM model, verified against 4 real APIs

**Decision:** the canonical SCM value types are a true common denominator across Bitbucket Cloud, GitHub,
GitLab, and Bitbucket DC — verified against their official API docs, not assumed. Key shapes:
- **`Author{providerUserId, username, displayName, email?}`** — key on the stable `providerUserId`
  (never the mutable username); `email` optional (only Bitbucket DC exposes it), never logged/persisted.
- **`DiffRefs{baseSha, startSha, headSha}`** on the PR — GitLab *requires all three* to anchor an inline
  comment; GitHub uses `headSha` as `commit_id`; Bitbucket needs none. Carry all; populate what's given.
- **`DiffLine{type, oldLine, newLine, content}`** — every diff line carries BOTH line numbers; this is
  what lets one `InlineAnchor` map to every provider's anchoring scheme.
- **`ThreadRef` is opaque** — a comment id for Bitbucket/GitHub/DC, a *discussion_id* for GitLab
  (GitLab threads are discussions, not comment chains).
- **`ScmIngress.verifySignature` is per-provider** — HMAC-SHA256 for GitHub/Bitbucket, a constant-time
  static-token compare for GitLab (`X-Gitlab-Token`, not HMAC).

**Why:** inline-comment anchoring + threading diverge hard across providers; modelling top-down from
Bitbucket would have broken GitLab (mandatory SHAs, discussion threading) and needed rework for
GitHub/DC. Verifying first means the plugin-first "any SCM" promise is real, not aspirational.

Full per-provider field mappings + quirks + sources: **SCM-MAPPING.md**.

---

## ADR-011 — Data model: no diff persistence, S3/MinIO for transient blobs, schema-per-service

**Decisions (reviewed):**
1. **Diffs are never persisted** — re-fetched from Bitbucket by `(repo, commit)`; `DiffFetched` carries
   metadata only. Minimizes stored source (a liability) and keeps replay correct.
2. **Object store = S3-compatible (MinIO self-host)** from v1 — not Postgres blobs — to avoid a later
   migration. Holds only **transient assembled-context**, client-side Tink-encrypted, TTL auto-deleted.
   Behind a `BlobStore` port (swappable to AWS S3 / GCS).
3. **One Postgres, schema-per-service** for v1 (logical ownership, simpler ops).
4. **Snapshots deferred** until streams grow.
5. **Findings** ride inline in `ReviewGenerated` (small) and are projected to a `review_finding`
   read-model table (encrypted message/suggestion) — not stored as blobs.
6. **`spire-ui` owns the dashboard read models** (status/thread/finding/event); the context-aggregation
   view lives in `spire-context-worker`. No dedicated projection service.

See DATA-MODEL.md.

---

## ADR-010 — Contract conventions: single-writer aggregate, integration-vs-domain events, reviewId keying

**Decision:** (1) The `ReviewLifecycle` aggregate is the **sole writer** of its domain-event stream;
workers never append to aggregate streams — they emit *integration* result events that sagas translate
into Record commands. (2) Two explicit event kinds: **integration events** (boundary/ingress/worker
results) vs **domain events** (aggregate-sourced source of truth). (3) Everything is keyed by
`reviewId` (= one aggregate per PR) for strict per-PR ordering. (4) The aggregate holds only
decision-relevant state (idempotency + completion); fine-grained progress lives in read models. (5)
Large blobs (diff, findings, context) are stored encrypted and referenced by id; events stay small.

**Why:** single-writer gives clean optimistic concurrency; the integration/domain split keeps the
aggregate pure while allowing async workers; reviewId keying makes ordering trivial; small events keep
Kafka healthy and avoid putting source code on the bus in cleartext. See CONTRACT.md.

**Confirmed facts:** SCM target = **Bitbucket Cloud** (`api.bitbucket.org/2.0`, App Password, signed
webhooks). Local dev = **docker-compose** (Redpanda + Postgres + Keycloak).

---

## ADR-009 — Clean-room, OSS-standard security (no private-code reuse)

**Decision:** Code Spire depends only on public building blocks. The private monorepo
(`encryption-common`, Keycloak config) is **design reference only — zero code copied**.

**Why:** Code Spire is public OSS that strangers self-host; it cannot ship private artifacts (users
don't have them), and copying private code into a public repo relicenses IP and risks leaking secrets
(Keycloak realm exports contain client secrets/redirect URIs). Reuse the *patterns*, not the *code*.

**The stack:**
- **Encryption at rest:** Google Tink (AES-GCM envelope, key ids + rotation), field-level via a JPA
  `AttributeConverter`. **Event payloads are encrypted** because findings/context items may quote source code (diffs themselves are never stored — ADR-011) —
  not just token columns.
- **Human auth:** `quarkus-oidc`, provider-pluggable (Keycloak recommended, not required); auth-code + PKCE.
- **RBAC:** roles `spire-viewer` / `spire-admin` via `@RolesAllowed`.
- **Webhook:** HMAC + source allow-list (machine, no OIDC).
- **Service→service:** OAuth2 client-credentials for REST; Kafka SASL/mTLS for the bus (most traffic).
- **Secrets:** env / K8s Secret / Vault, never in image.

**Later:** if a piece (likely encryption) proves broadly reusable, extract it to its *own* public
library under Apache-2.0 that both the monorepo and Code Spire depend on. See SECURITY.md.

---

## ADR-008 — Microservices (revised; supersedes the earlier modular-monolith call)

**Decision:** Multiple independently-deployable Quarkus services over a **Kafka** event backbone:
`spire-gateway`, `spire-orchestrator`, `spire-review-worker`, `spire-context-worker`,
`spire-indexer` (P3), `spire-ui`, + shared `spire-contract` lib. Kafka is a **v1 dependency**.

**Why (revised):** the earlier modulith call assumed building the platform from scratch. The author
runs a mature Maven microservice platform (Keycloak, gateways, devops) and prefers this topology as
the primary supported deployment — the fixed cost of another service is already paid, and the
event-driven design maps naturally onto per-service choreography.

**Consequences:** a durable broker is required from day one (Kafka/Redpanda; in-memory connector kept
for dev/test). `spire-orchestrator` owns the event store; workers are stateless consumers/producers.
Per-service durability via transactional-outbox → Kafka → idempotent consumers (at-least-once).
Heavier for external adopters — accepted as an explicit choice (ADR-006 is personal/OSS but the author
optimizes for their own topology; simplicity for strangers is secondary).

**Note:** the original modulith rationale (trivial one-container run) still stands as a *possible*
future "all-in-one" packaging if broad adoption ever makes it worthwhile — not pursued now.

**Build sequencing (refinement).** Separate services cannot talk over the SmallRye *in-memory*
connector (it doesn't cross process boundaries), so **Phase 0 runs all modules in one process** (the
in-memory connector as a dev/test harness) to prove the pipeline; **Phase 1+ split into the `spire-*`
deployables over Redpanda/Kafka.** The **target topology stays microservices** — only the build order
is modulith-first, which also de-risks single-process timers and idempotency before Kafka is added.
Modules are written behind the ports from day one so the split is a wiring change, not a rewrite.

---

## ADR-007 — Event store: Postgres for v1; KurrentDB as an optional adapter, not the default

**Decision:** v1 uses an append-only **Postgres** table behind an `EventStore` port. **KurrentDB**
(the rebranded EventStoreDB, first release under the new name = KurrentDB 25.0, 2025) is kept as a
*possible pluggable adapter*, not a hard dependency.

**Why not KurrentDB as the default, despite the best technical fit:** KurrentDB is event-native
(streams, append-with-expected-version, catch-up subscriptions, `$all`, projections) with an official
Java SDK — genuinely the most purpose-built option. **But since v24.10 it is licensed under Event
Store License v2 (ESLv2), a variant of the Elastic License v2 — explicitly NOT OSI open source, i.e.
"source-available."** ESLv2 restricts offering it as a hosted/managed service and gates enterprise
features behind a paid key. For a **public Apache-2.0 project** that others will self-host (and we
might one day host), hard-depending on a source-available, competitor-restricted datastore is a
strategic liability and off-putting to contributors. Self-hosting our own reviews would be fine; a
core dependency is not.

> **Premise updated by ADR-021** (the decision is not): Code Spire is no longer "a public Apache-2.0
> project" — its services are FSL-1.1-ALv2. ADR-021 explains why that does not license a
> source-available *hard dependency* here. Postgres over any source-available engine stands.

**Consequence:** The `EventStore` port hides the choice. v1 = Postgres append-only (permissive,
zero new moving parts, trivially embeddable). If we outgrow it, evaluate license-clean options
(Postgres + thin event-store layer, Marten-style patterns) before any source-available engine. Anyone
who wants KurrentDB's subscriptions/projections can write the adapter.

Sources: https://github.com/kurrent-io/KurrentDB ·
https://www.kurrent.io/releases/kurrentdb/25-0/ ·
https://www.kurrent.io/blog/introducing-event-store-license-v2-eslv2 ·
https://discuss.kurrent.io/t/important-information-eventstoredb-is-transitioning-to-event-store-license-v2-eslv2-with-the-upcoming-24-10-lts-release/5423

---

## ADR-006 — Personal open-source project

> **Partly superseded by ADR-021.** The licence choice is no longer Apache-2.0 repo-wide: the
> libraries and plugin SPI are Apache-2.0, the runnable services are FSL-1.1-ALv2, and the project
> is source-available rather than open source. Everything else below still holds — personal, public,
> built in private time, domain-neutral, no employer entanglement.

**Decision:** Code Spire is a personal, public open-source project (intended Apache-2.0), built
in private time — not internal tooling.

**Why:** The fillable market gap (plugin-first + self-hosted whole-repo RAG + residency-friendly)
is broadly useful, not employer-specific. Open-sourcing brings more options to a market where the
only mature OSS option (PR-Agent) is Python/single-shot and the good tools are closed SaaS. Keeping
it public also sidesteps any internal-IP entanglement.

**Consequence:** All docs are domain-neutral (no employer references). License decided before first
commit. Maintenance is a real commitment (issues, CVEs, releases) — accepted as the cost of the bet.

---

## ADR-005 — Event Modeling as the design method

**Decision:** Model the domain with Event Modeling; formalize with the Fraktalio
`Decider / View / Saga` triad.

**Why:** The review pipeline is a sequence of state changes reacting to facts — a natural fit.
Event Modeling gives a shared blueprint (slices), and the fmodel formalism maps cleanly to pure,
testable, event-sourced components. See [EVENT-MODEL.md](EVENT-MODEL.md).

---

## ADR-004 — Fully event-driven core, no synchronous processing

**Decision:** Components communicate only via asynchronous events/commands (choreography). The only
synchronous edges are at the system boundary (inbound webhook → 202; outbound SCM/LLM API calls),
isolated inside adapter plugins.

**Why:** (1) It is the structural enabler of the plugin-first goal — a plugin is a component that
subscribes to and emits events, so capabilities attach with zero core change. (2) Replayable,
auditable review history. (3) Natural back-pressure and horizontal scale for PR bursts.

**Consequence:** Requires an event store + messaging backbone (SmallRye Reactive Messaging over the
Kafka protocol — Redpanda/Kafka from v1; in-memory connector for dev/test). Idempotent deciders keyed
by event id. Slightly more upfront machinery than a request/response service — accepted.

---

## ADR-003 — Stack: Quarkus + WebSockets + LangChain4j

**Decision:** Quarkus (Java) reactive core; SmallRye Reactive Messaging as the event bus; Quarkus
WebSockets Next for live read-model/token push; LangChain4j for LLM provider adapters.

**Why:** Matches the author's Java competency (explicit non-preference for Python — the deciding
factor against forking PR-Agent). Quarkus gives reactive messaging, CDI-based plugin discovery,
fast startup, and GKE/container friendliness. WebSockets carries the read side / live dashboard.

---

## ADR-002 — Build (hybrid greenfield), do not fork PR-Agent

**Decision:** Greenfield in Quarkus, but **learn from PR-Agent's hard-won algorithms + prompts**
rather than rediscover the same problems from scratch.

> **What actually shipped** (recorded 2026-07-26, during the ADR-021 licensing pass). The original
> wording of this decision was "port PR-Agent's algorithms + prompts", and ARCHITECTURE.md §7 planned
> to convert ~1,500 lines of its Jinja templates. Neither happened. PR-Agent was read as prior art
> (RESEARCH.md §3) and **no upstream code was used** — verified by comparing the shipped code against
> v0.38.0's source, recorded as RESEARCH.md §4: `spire-diff` and `spire-llm` are independent
> Java implementations against Code Spire's own model, and the prompts in `PromptCatalog` are written
> here — a different structure (untrusted-data fencing, our JSON findings contract, reconcile
> verdicts) and a tenth the size. Credit is recorded in `NOTICE`. The wording is corrected because
> the plan's language described the codebase inaccurately, not because the plan was wrong to make.

**Why:** A 5-part code review of `qodo-ai/pr-agent` (22k LOC Python) found: SCM abstraction 3/5
(a 50-method God-object ABC; **thread-reply and PR-author are unimplemented on both Bitbucket
providers** — exactly the two features needed); plugin extensibility **2/5** (hardcoded dispatch
dict, single-shot engine with no tool-use loop, no hook point for RAG); LLM layer 3.5/5 (embedded
LiteLLM; the diff/token/prompt logic is the real IP); RAG/memory **0/5** (diff-only reviews; its one
vector feature indexes *issues, not code*, GitHub-only — the differentiator is greenfield either
way); quality 3/5 (stateless, but 729× global-config coupling).

Cost: extend Python ≈ 5–9 pw · full greenfield ≈ 12–20 pw · **hybrid greenfield ≈ 8–12 pw**.
Extending is ~2× cheaper but saves only ~2k LOC of diff algorithms (which are *portable*) while
leaving the plugin system, RAG/memory, and Bitbucket thread-reply/author to build anyway — on top
of a Python codebase that structurally fights the agentic vision and won't be staffed.

**Port faithfully:** `git_patch_processing.py`, `pr_processing.py`, `token_handler.py`/`clip_tokens`,
YAML-repair, and the ~1,500 lines of prompt templates (→ Qute). **Build clean:** the event-driven
core, the plugin SPI, segregated SCM ports (thread-reply + author first-class), the context-provider
pipeline, injected config.

---

## ADR-001 — Self-hosted, provider-agnostic, one-bot reviewer

**Decision:** A single bot service reviews every PR in a workspace via a workspace/project-level
webhook + one service identity — no per-seat licensing. Source-control platform, LLM provider,
context sources, and storage are all pluggable and chosen at configuration time (no hard defaults;
fail-fast if unset). Code and inference can stay entirely self-hosted.

**Why:** Rules out per-seat SaaS (Rovo Dev is per-user; Qodo Merge/CodeRabbit are per-contributor
and/or SaaS-egress). Greptile — the closest inspiration — does not support Bitbucket at all and is
closed. The one-bot + webhook model is what makes "all PRs, author-agnostic, no seats" true.
Author identity is optional data captured on every event (per-user analytics later), never a gate.

**On LLM routing:** do **not** route inference through GitHub Copilot's backend — it has no official
API; only reverse-engineered OAuth proxies exist (unsupported, ToS-risky). Use direct provider APIs
(Vertex/Anthropic/Azure) or in-cluster models (Ollama) via LangChain4j, selected at config.

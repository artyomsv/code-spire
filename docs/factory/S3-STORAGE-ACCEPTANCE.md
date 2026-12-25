# Finished builds in an S3 store: acceptance record

A finished factory build that waits for a person or a check can be kept in an S3 bucket and not on a disk. This record holds the
live proof of artyomsv/code-spire#676, the last task of part 3 of artyomsv/code-spire#666 (ADR-053).

The checks ran on 2026-12-24, 16:58 to 20:46 UTC, on the operator's machine, on Kubernetes and on Docker. **They found two faults.** Both are
repaired and were seen working in the same run. Their tests ran in CI later, and each guard of the repairs was checked by mutation.

**No cloud store and no public store was tested.** The operator chose a local MinIO in place of the planned step on the home cluster with a public
TLS store. "TLS" below means a certificate of a test authority that was put into the images of the test.

- **Cluster:** an own kind cluster (3 nodes, Calico, node-local disks), and the chart of the tested commit.
- **Docker:** one run worker as a container with the Docker socket, on the same machine. It used the database, the broker and the orchestrator of that cluster.
  The Compose files were not used. The permit of a delivery was set to 300 s. That is what a stored build gets on Docker by default; a build on disk gets 30 s there.
- **Code:** master with artyomsv/code-spire#740, at `3b311d83e`. Images were built on the machine. After the two repairs the orchestrator, the UI and the run
  worker were built again. Most Kubernetes checks ran before that. The repairs and all Docker checks ran after it.
- **Store:** MinIO `RELEASE.2025-09-07T16-13-09Z` with two buckets. Each key had the policy of deploy/README.md for one bucket. The address was in turn
  `https://` and `http://`, both private.
- **The agent:** a stand-in, a script in the place of the Codex program. It calls no model.
- **The items:** 34 tickets of artyomsv/spire-test-2 whose titles start with `TEST`, preparation `composed`, reviews and land switched off. They made 37 builds, three of them after Retry build. A fourth retry failed before it started.
- **The settings** were changed with the requests that the Build storage card makes, not by hand in the card.
- **The evidence:** the store's own list of requests, the rows of the database, each object of the run namespace or of the Docker daemon as it
  came and went, and the logs. Each fault of the store was caused, not waited for.

## Kubernetes

| Check | Result | What was seen |
|---|---|---|
| Test in the settings | Passed | The right keys pass over `https` and `http`. A wrong secret key and a wrong bucket both say "access denied": MinIO gives the same answer for both. |
| One ticket to a pull request | Passed | The object was stored, and 2 s later the disk claim was gone. Only the anchor stayed. The check and the publisher read the object once each. The object was deleted after the delivery. |
| Retry build on another node | Passed | The first node was closed for new pods. The second build ran on another one, mounted nothing of the first build and read it from the store. Its check found the files of both builds. |
| An `http://` store | Passed | The disk stayed until about 45.5 minutes after the upload. The worker then read the whole object once, and the claim went. After that one build was delivered and one was retried from the store. |
| The store stops during a build | Passed | The gate tried for 4 min 38 s. The build stayed on its disk and was delivered with the store still off. The run page says "Disk, although S3 was selected: the store did not answer". |
| New keys while a build waits | Passed | The old key was removed at the store. The build was delivered with the new one. |
| Disk is selected while a build waits in the store | Passed | That build was delivered from the store. The next three builds made no upload. |
| Another bucket while a build waits | Passed | The old build was read from the first bucket and deleted there. The next build went to the second one. |
| The store stops before a delivery | Passed, with fault 1 | Nothing was pushed. The permit was given back and the item waited. When the store answered, one publisher pushed once, with no click. Retry build was refused meanwhile, and its decision stayed open. |
| Only the run worker cannot reach the store | Passed, with fault 1 | Three permits were given back. The delivery went on by itself after the way was open. |
| A stopped item | Passed | With a retention of 5 minutes, the build was released 6 minutes after the stop and its object was deleted a minute later. |
| An upload that is too slow | Passed | 20 MB at 20 kB/s. The gate ended at its limit of 9 minutes, and the build stayed on its disk. The run page says that the upload took too long. |
| A wrong store rule in the chart | Passed | The build stayed on its disk and was delivered. The run page says that the store did not answer. |
| Keys in logs and objects | Passed | 587 files: the logs of the services and of all containers, the pods with the agent's, events and ConfigMaps. No store key, forge token, signed link, object address or bucket name. A value that was put there on purpose was found. |
| Another run's id | Passed | The object is not readable as it is. The build's own key and run id open it. With another run id, or with another run's key, it does not open. |

## Docker

| Check | Result | What was seen |
|---|---|---|
| Test in the settings | Passed | As on Kubernetes. |
| One ticket to a pull request | Passed | 3 s after the upload no container, volume or network of the run was left. The check and the publisher read the object once each. It was deleted after the delivery. With three builds waiting, the host had nothing of any run. |
| Retry build | Passed | The second build read the first one from the store. Its check found the files of both. |
| The store stops during a build | Passed | The upload ended after 7 s, because the address refused at once. The build was delivered from its disk with the store off, and its volumes were then removed. |
| The store stops before a delivery | Passed | The permit was given back. The item page and the bell said why. When the store answered, one publisher pushed once, with no click. |
| A stopped item | Passed | With a retention of 2 minutes, the object was deleted 4.5 minutes after the stop. |
| Keys in logs and in `inspect` | Passed | The 53 logs that had text hold none. In 130 `inspect` outputs the agent, its checks and the proxies hold none. The signed link is in the environment of the containers that run trusted code (clone, upload, preparation of a check, publisher), and the store's secret key is nowhere. |
| Another run's id | Passed | As on Kubernetes. |

20 of the 34 items reached a draft pull request, one for each. The two that were built again on Kubernetes and the one on Docker
had the files of both builds. No pull request got a review.

## Numbers

One machine, a store on the same machine, few samples. They are no promise for a cloud store.

| | Small build (about 720 bytes) | 20 MB | 50 MB |
|---|---|---|---|
| Upload of the object | 9 to 76 ms | 1.8 to 3.1 s | 3.0 to 3.5 s |
| Download of the object | 1 to 2 ms | 1.2 s | 2.8 s |
| End of the agent to end of the gate, S3 | 18 to 23 s | 24 to 30 s | 34 to 35 s |
| The same, disk only (one build each) | 20 s | 21 s | 23 s |

- Two small builds took 64 s and 80 s, because the cluster itself was slow at that time.
- Of each gate, about 10 s go to the start of its pod and the check of its network, with a disk too.
- A store that gave no answer added about 4.5 minutes to the build on Kubernetes. The build holds its slot during that time.
- **Disk:** at one moment 10 builds waited with 6 claims. Four were builds on disk and two were in the `http` store and still in their 45 minutes. The four in the `https` store had no claim.
- On Docker the upload container ran for about 3 s.

## Faults found

1. **The item page did not say that the store is silent.** The bell did; the Deliver step said only that the phase had started. *Repaired:* the page
   names it. Seen live on Kubernetes: the text came 7 s after the approval and went after the delivery, with no reload.
2. **A corrected store rule did not reach a delivery that waited.** A publisher that could not read the store left its network policy, and the
   next publisher of that delivery used it again. So a chart with the right rule did not help it. *Repaired:* the policy is made again for each publisher. Seen live: the
   same delivery ended 31 s after the new rule was in place, with one push and no click. The first form of this repair failed where a network plugin holds
   an old policy with a finalizer. The changed form ran live on the same day with one more ticket: a finalizer held the old policy for about 8 s.
   Meanwhile there was no publisher and no mark of the permit. After it the new policy was made and the build was delivered, with no click.

**Both repairs were changed after this run.** The network rule in its last form ran live on 2026-12-25 (below). The code review of artyomsv/code-spire#748 found more:

- In the run, a publisher went on with the old policy when that was still there after 20 seconds. Now it is not started. The permit is given back, and the delivery is tried again.
- In the run, the policy was made again for each publisher. Now only a publisher that reads the store does it, and only when the policy differs.
- A publisher whose policy is not ready in time does not make the store count as silent, and the item and the bell name the publisher. One that reads the disk waits 5 seconds at most.
- The delete of an old policy names the version that was compared.
- The question whether the build may still be published is now asked again after the wait, before the permit is marked.
- An open page of an item now gets a notice only when the wait begins or ends, not at each try.

## The last form of the network rule, live on 2026-12-25

02:36 to 04:56 UTC, commit `ae7ddff2e`, which has the same code as master at `aa30adaa0`: the local kind cluster, MinIO over `https` with the test authority, a new database, the stand-in agent, and seven new tickets
of artyomsv/spire-test-2. The orchestrator, the run worker and the dashboard were built from that commit. The other images were older; the publisher's module had no change since then.

| Check | Result | What was seen |
|---|---|---|
| One ticket to a pull request | Passed | Stored, the disk gone 2 s later, checked, one pull request, and the object deleted after it. |
| The store rule is corrected while a delivery waits | Passed | Three tries under a wrong port pushed nothing. The next try after the correction made the policy again and delivered about 2 minutes after the correction: one pull request, no click. |
| An old policy that a finalizer holds | Passed | Four tries ended after about 20 s each. There was no publisher pod, no Secret of it and no mark of the permit. Each permit was given back with `publisher_not_ready`. The log named the policy and said to look for a finalizer. The bell and the item's data named the publisher. After the finalizer was removed, one publisher delivered in 41 s: one pull request, one commit. |
| Another item meanwhile | Passed | Retry build of a build in the same store was not refused, and its run started. |
| The item's page in the dashboard | Passed | A later ticket, with its page open and never loaded again. It named the store, then the publisher one second after the permit was given back, and then nothing. The pull request followed. No click. |
| A next try with an equal policy | Passed | Two items, three tries each, a new pod each time. The policy stayed the same object. |

**Seen beside it:** the bell went on to say that the store gives no answer after the rule was right, until the next try of that delivery.

**Not run:** the limit of 5 seconds for a publisher that reads the disk, and an API server that fails.

## Limits that were seen, not repaired

- **One item stopped with `publication_permit_expired`.** The run worker was restarted by a chart upgrade while a publisher ran. A new worker takes over a
  publication only when the old worker's lease is stale (10 minutes), and the permit lives 5 minutes. This rule is older than the store. Its object
  was released and deleted. Drain the deliveries before an upgrade.
- **A store that goes silent just after Retry build was sent** failed the retry and its item, on Docker, with 4 s between the two. deploy/README.md names this limit.

## What the proof did not cover

- **A cloud store or a public certificate:** AWS S3, Cloudflare R2, DigitalOcean Spaces and others. Garage and SeaweedFS neither.
- **A model.** Each agent was a script.
- **A plan of several steps, a land fix and a review fix** with a build in the store.
- **The home cluster, DOKS, `spired.dev`, a Linux Docker host and the Compose files.** Docker was Docker Desktop on Windows.
- **On Docker:** the default permit of 30 s for a build that fell back to its disk, new keys, a change to disk or of the bucket, an `http` store, a slow or large upload, and a killed run worker.
- **A node that dies, two run workers, a corporate proxy, IPv6** and a build of more than 50 MB.
- **The upgrade and the rollback** of docs/HISTORY.md. The test database was new.
- **The repaired code in CI.** Its new tests were not run before this record was written.

## What stays

The tickets and pull requests are closed and their branches are deleted. Both buckets are empty. The test cluster stays for the next live test.

# A run worker finishes its work before it stops: acceptance record

A run worker that is asked to drain takes no new work, finishes what it has, and then stops. On Kubernetes each deploy asks for it, on Docker
a person does. This record holds the live proof of artyomsv/code-spire#678 (ADR-050, amended 2026-12-24).

The checks ran from 2026-12-24 23:43 UTC to a little after 02:06 UTC the next day, on the operator's machine. **The drain lost no work that the guide does not name.** They found one stop that was
too long, one thing that the guide did not say, and one fault that is older than the drain.

- **Cluster:** a local kind cluster with a release of its own: its own database, message broker (one node, Redpanda v26.1.12) and identity provider.
- **Code:** commit `5f95b9766` of this change together with the branch of artyomsv/code-spire#748, before both were merged. Two image tags held the same images, so an upgrade changed only the tag.
- **The chart:** 2 review slots, 2 build slots, the quota of the guide's table for 2 builds, and `runWorker.drainSeconds` as shipped (5640).
- **The agent:** a stand-in. No model was called.
- **The work:** tickets of a test repository, and runs that were started by hand.

| Check | Result | What was seen |
|---|---|---|
| `helm upgrade --wait` with a build, a check and a delivery at work, and a run and two tickets that wait | Passed | The old pod got its stop only when the new one was ready. Helm returned after 54 s and did not wait for the old pod. The old worker finished all three in about 9 minutes and ended by itself. The new one took the waiting work. 6 runs, 5 checks and 6 pull requests, nothing twice. |
| `runWorker.drainSeconds: 60` | Passed | The new worker refused to start, and named both numbers. It was never ready, and the old one went on. |
| A stop past the time limit (hook 90 s, set by hand) | Passed | The log named both runs that were cut. The manual run was reported at once (`worker_stopped`), the build by the next worker 9 min 59 s after the stop began. The pod was gone after 108 s. |
| A cancel during a drain | Passed | The old worker heard it, and the run was cancelled 8 s later. |
| The broker goes away during a drain and comes back after 7 minutes | Passed, with fault 3 | The old pod waited. 10 s after the broker was back the result was out, and the drain ended. One pull request. |
| `kubectl delete pod` with two builds at work | Passed | A new worker was ready after 32 s. The old one finished both builds in 9.5 minutes. A delivery that came meanwhile was made once. |
| The worker cannot write its heartbeat in a drain | Passed | After 300 s without one the drain ended early. The log named both builds, and the next worker reported them. |
| The drain is ended by hand while a result is owed and the broker is away | Passed, with faults 1 and 2 | The log named the lost run. The stop took 63.2 s, and the pod was gone after 67 s. |
| Scale to 0 with a build at work | Passed, with fault 3 | The pod waited for the build. After a scale to 1 a new worker stood beside it. The new worker made a cancel that the old one did not hear. |
| The token of the pod | Passed | It lives 34200 s, as the chart asks. 32460 s were left in the drain. |
| `spire-drain` on Docker | Passed | With nothing in hand it ended with 0 after 9 s. With a run at work it ended with 0 a second after the run. Too little time ended with 1, and another user with 2. A run that was asked for in the drain ran on the next container. |

## Faults found

1. **A stop took longer than the pod's time.** With the broker away it took 63.2 s, and a pod has 60 s after its drain. With the broker there it took 8 to 15 s. *Repaired after this run,
   and not run live again:* the worker waits 2 s for the close of each Kafka producer, and not 10. Only the results of runs keep 10 s. The most likely cause, from reading the library: it closes its
   connections last and one after the other. The builds are interrupted before that. A kill at 60 s could still lose a result that was being sent again.
2. **A lost result leaves its run "running".** The guide said that the result is lost. It did not say that the run also holds a build slot until `SPIRE_FACTORY_SLOT_HOLD_LIMIT`, 90 minutes after
   its agent started, and that a cancel does not free it. *The guide says it now.* The behaviour is the same.
3. **After a restart of the broker, some channels read nothing more, and the health says UP** (artyomsv/code-spire#749). It came after 3 of 3 restarts, in the orchestrator and in the run worker, not
   always on the same channels. The worst effect: a delivery whose check had passed was not heard, and its item stopped with `publication_permit_expired`. A restart of both services cured it. The drain does not
   cause it. *Not repaired.*

**Not faults.** The old pod's readiness says 503 in a drain, and its liveness stays up. When two workers live, both hear a permit, one uses it, and the other logs `publication permit was not claimed`.
Closing a ticket or taking its label off does not stop a build that runs, with a drain or without.

## Not run

- A real `/fix`. The stack had no review with a finding, so a run that was started by hand took its place. It uses the same lane, and its result is also kept in memory only.
- A review, a seat sign-in, a take over or a Stop of a work item during a drain.
- A drain near its 94 minutes. The longest one took about 9.5 minutes, so no call was made near the end of the token's life.
- The drain of a node (`kubectl drain`), and `docker compose`: the containers were started with `docker run` and the settings of the compose file.
- Fault 3 on master alone, or with another version of the broker.
- What changed after the run: two startup checks that now run before the worker reads its first message, a token that lives at least 600 s, and the repair of fault 1.

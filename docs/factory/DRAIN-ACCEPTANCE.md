# A run worker finishes its work before it stops: acceptance record

A run worker that is asked to drain takes no new work, finishes what it has, and then stops. On Kubernetes each deploy asks for it, on Docker
a person does. This record holds the live proof of artyomsv/code-spire#678 (ADR-050, amended 2026-12-24).

The checks ran from 2026-12-24 23:43 UTC to a little after 02:06 UTC the next day, on the operator's machine. **The drain lost no work that the guide does not name.** They found one stop that was
too long, one thing that the guide did not say, and one fault that is older than the drain.

- **Cluster:** a local kind cluster with a release of its own: its own database, message broker (one node, Redpanda v26.1.12) and identity provider.
- **Code:** commit `5f95b9766` of this change together with the branch of artyomsv/code-spire#748, before both were merged. Two image tags held the same images, so an upgrade changed only the tag.
- **The chart:** 2 review slots, 2 build slots, the quota of the guide's table for 2 builds, and `runWorker.drainSeconds` as shipped then (5640). The default is higher now (6000).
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

1. **A stop took longer than the pod's time.** With the broker away it took 63.2 s, and a pod had 60 s after its drain. With the broker there it took 8 to 15 s. *Repaired,
   and run live again (below):* the worker waits 2 s for the close of each Kafka producer, and not 10. Only the results of runs keep 10 s. The most likely cause, from reading the library: it closes its
   connections last and one after the other. The builds are interrupted before that.
   A stop with a specification run at work still took 75.3 s, so a stop has 90 s now. That number itself did not run live. A kill after it could still lose a result that was being sent again.
2. **A lost result leaves its run "running".** The guide said that the result is lost. It did not say that the run also holds a build slot until `SPIRE_FACTORY_SLOT_HOLD_LIMIT`, 90 minutes after
   its agent started, and that a cancel does not free it. *The guide says it now.* The behaviour is the same.
3. **After a restart of the broker, some channels read nothing more, and the health says UP** (artyomsv/code-spire#749). It came after 3 of 3 restarts, in the orchestrator and in the run worker, not
   always on the same channels. The worst effect: a delivery whose check had passed was not heard, and its item stopped with `publication_permit_expired`. A restart of both services cured it. The drain does not
   cause it. Recovery remains unverified. Keep restarting the orchestrator and run worker after each broker restart on unverified installations.
   Use the separate [no-restart procedure](KAFKA-RESTART-ACCEPTANCE.md) and [evidence sheet](KAFKA-RESTART-EVIDENCE.md) for isolated trials.

**Not faults.** The old pod's readiness says 503 in a drain, and its liveness stays up. When two workers live, both hear a permit, one uses it, and the other logs `publication permit was not claimed`.
Closing a ticket or taking its label off does not stop a build that runs, with a drain or without.

## The stop again, with the repair

2026-12-25, from 04:56 UTC, run worker and chart of commit `9468d8825`, the same cluster and the stand-in agent. One measurement each.

| Check | Result | What was seen |
|---|---|---|
| `helm upgrade` with a run at work | Passed | The new worker was ready, the old one finished its run (one pull request) and then stopped in 8.6 s. |
| The stop by hand, the broker away, a result owed | Passed | 35.9 s, and the pod was gone after 37.3 s. Before the repair: 63.2 s and 67 s. The owed result is lost, as the guide says. |
| The same, with a specification run at work too | Too long for 60 s | 75.3 s, and the pod was gone after 77.8 s. The pods of the specification run were gone after 8 s. The waits of the reports came first, for about 45 s, and then the closes. Nothing was killed, because the drain of that pod was not over. The next worker reported the specification run 10.7 minutes later (`SANDBOX_LOST`). |
| The stop by hand, the broker away, a run that pushes and a specification run at work | Passed, one part not seen | The pods of both runs began to end after 2.4 s and were gone 8.0 s after the command. With the broker away only the next worker can report such runs. For the run that pushes that report was not seen: its row was closed by hand in the clean-up. The stop took more than 74 s; its exact end was not recorded. |

After this a stop got 90 s in place of 60: after a drain, at a restart by a probe, and on Docker.

## Not run

- A real `/fix`. The stack had no review with a finding, so a run that was started by hand took its place. It uses the same lane, and its result is also kept in memory only.
- A review, a seat sign-in, a take over or a Stop of a work item during a drain.
- A drain near its full time (94 minutes then, 100 now). The longest one took about 9.5 minutes, so no call was made near the end of the token's life.
- The drain of a node (`kubectl drain`), and `docker compose`: the containers were started with `docker run` and the settings of the compose file.
- Fault 3 on master alone, or with another version of the broker.
- What changed after the runs: the 90 s of a stop, and a token that lives at least 600 s. A refusal of the two startup checks at their new, earlier place did not run live either.

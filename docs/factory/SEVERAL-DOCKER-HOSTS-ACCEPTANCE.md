# Two Docker hosts: acceptance record

Two hosts with Docker share the factory work of one installation, and a build is checked and delivered by a host that can read it. This record holds
the live proof of artyomsv/code-spire#680, part of artyomsv/code-spire#666.

The checks ran from 2026-12-25, 22:52 UTC, to 2026-12-26, about 02:30 UTC, on the operator's machine. All times are UTC. **All 12 cases passed.** Case 1 found one fault in the guide. **One statement for a host that
never comes back failed as the guide had it,** and worked after a repair.

- **Code:** commit `632d3bc82` of the branch. **These changes came after it and did not run live with two hosts:** the repeated tries and the give-back of a permit (artyomsv/code-spire#762); the name of a build without a host, the table `run_host`, and the second look at the host before a takeover and before the end of a delivery
  (artyomsv/code-spire#764); which deliveries of another host a worker may take over or end, and which containers it removes (artyomsv/code-spire#765). They change the code of cases 4, 8, 9, 11 and 12.
- **Hosts:** two Docker-in-Docker containers on one PC. A is the first host, with all parts. B is the second one, with the run worker only. They are not two machines.
- **The network** between them was a plain one, and not WireGuard.
- **The agent:** a stand-in. No model was called.
- **The work:** tickets of artyomsv/spire-test. In the text below a number alone is a ticket or a pull request there.
- **The approval gate** of this set-up is before the check, and the delivery has no gate of its own.

| Case | Result | What was seen |
|---|---|---|
| 1. The guide, steps 1 to 5; in step 2 a start script in place of WireGuard and systemd | Passed, with fault 1 | Two hosts with two names, 1 slot and one partition each. B had no image of the product before and pulled them by the guide. The two shared ports were on `10.77.0.1` only. |
| 1. The firewall rules | Passed | From a container, on Docker's default bridge and on another network, on both hosts: 34767 open, 34792 and 34732 closed. Without the rule all three were open, and with it again the two were closed. They were closed also after a restart of B and then of A: the start script of the test hosts made the rule before Docker, in place of systemd. From host B itself they were open. |
| 2. S3 store, four tickets | Passed | Two were built on A and two on B. A delivered all four, so two builds of B crossed over. Each check ran on the host that built. Each ticket got one pull request (341 to 344). |
| 3. What is left after case 2 | Passed | Less than one minute after the last delivery: no container, volume, network, guest row or object of the four. |
| 4. S3 store, the run worker of B is stopped, approve | Passed | A checked and delivered the build of B (ticket 345, pull request 347). It never waited for its host. Nothing was left on A or B. |
| 5. Disk, B is stopped before the check | Passed | The check of B's build (ticket 349) waited with the reason `held_on_another_host`, and the bell had `FACTORY_HOST_AWAY`. Meanwhile A built, checked and delivered another ticket (351, pull request 353). |
| 6. B is back | Passed | 20 s after the start of B the same check was sent, and it passed 14 s later on B. B delivered it (pull request 354). |
| 7. Disk, `SPIRE_FACTORY_HOST_WAIT=2m`, B stays off | Passed | After 2 min 5 s the check of ticket 357 ended as "could not run" (`verify_could_not_run`). Retry build waited 2 min 11 s more and then started from the base. A built, checked and delivered it. |
| 8. Disk, a delivery while B is stopped | Passed | The check ended as "could not run", and a person chose Accept unverified (ticket 355). The delivery then waited 5 min 25 s with `build_host_away` and no permit, longer than the host wait of 2 minutes. The bell had `WORK_DELIVERY_HOST_AWAY`. 45 s after the start of B it had its permit, and B delivered it (pull request 361). |
| 9. The retention of another host | Passed | Two stopped items, 363 on B and 364 on A. With a retention of 3 minutes on A and 7 days on B, the cleanup of A released 364 only. 363 kept its two volumes on B for more than 12 minutes. After B got 3 minutes too, its own cleanup released 363 and the old build of case 7. Then no container, volume, network or guest row of any run was left. |
| 10. A check at the wrong host | Passed | The command of a check was copied by hand to the partition of B, while a table lock kept A from its claim (ticket 366). B logged that the build is on the other host, gave it back and started nothing. 16 s later the check had passed on A, with one claim and one row. A delivered it (pull request 368). |
| 11. B dies with a permit of a build of A | Passed | S3 store, ticket 369. B was killed one second after its publisher had started, with its way to the forge blocked. The item stopped 5 min 4 s after the permit with `publication_permit_expired`. After 12 stale times, 44 min 5 s here, A ended the publication, and its retention then removed the build and the object. A never started a publisher. When B was back, it removed its dead publisher container and the guest row within about 2.5 minutes. No branch of the ticket was on the forge. |
| 12. One host gets a new name, first way | Passed | A started with another name, and its log had one warning with six statements. With a host wait of 2 minutes the check of ticket 373 ended as "could not run", and the deliveries of 372 and 373 waited. The six statements of the guide ran without an error and were equal to those in the log. About 80 seconds later both builds were delivered under the new name (pull requests 374 and 375). |
| 12. The same host gets its old name back, second way | Passed | With a cleanup each minute, the run worker told the orchestrator that the build of ticket 376 was on its disk. The check then ran and passed with no SQL, and the build was delivered (pull request 377). |
| A host that never comes back: look, repair, list | Passed | B was killed with one build on its disk (379), one in the store (381) and a run by hand at work. The look showed the two builds. In `work_run` the repair changed the row of 379 only, and no row of A. It also cleared `held_host` in five rows of `factory_run`. The statement for a build in the store and the one for guest rows found no row, because the disk of 381 was already dropped. A delivered 381 (pull request 383). 379 stopped with `publication_permit_expired` about 40 s after its approval, as the guide says. The list had one row, the run by hand. |
| A host that never comes back: end the run | **Failed,** fault 3 | The statement gave an error and the run stayed `running`. After the repair it said `UPDATE 1`, and a second time `UPDATE 0`. |

## Faults found

1. **Step 5 of the guide said "You must see two rows", and there was one more.** It had 0 slots, no partition and an old `seen_at`. Step 3 makes the broker new, so the old run worker cannot send its last status, and its row
   stays up to 24 hours. *Repaired in the guide:* the query reads only rows of the last 90 seconds, and the text says what an old row is. The new query did not run live.
2. **The `ui` container read `unhealthy` and served the page.** Its check calls `localhost`, which is `::1` in this Docker 29, and nginx listens on IPv4 only. It is not a fault of artyomsv/code-spire#680.
   *Repaired after this run,* and not run live: the check calls `127.0.0.1`.

3. **The statement that ends a run of a lost host failed:** `relation "work_phase_attempt" does not exist`. A trigger on the status of `factory_run` (V154) names its tables without a schema. The service has `orchestrator` in its search path, and
   the `psql` of the guide does not. *Repaired:* the guide sets the search path first, and that was tried here on this run. A test now runs the statements of the guide as `psql` does.
   The cure at the root would be a trigger function with a search path of its own. It needs a migration and was not made.

**Seen on the way:** `spire-drain` ends with 2 ("the run worker did not answer") in the first minute after a start. Its table of exit codes says so, and the guide for the second host does not.

## What the proof did not cover

- **WireGuard, `ufw` and a real virtual machine.** Both hosts were on one PC.
- **systemd.** The unit `spire-ports.service`, its order before Docker, `wg-quick@wg0` and the Docker lines of step 2, point 6, did not run.
- **The guide without a restart of the first host.** After step 3 the whole of A was restarted for the firewall check, and with it the orchestrator. The guide did not ask for a restart of the orchestrator then. It does now (artyomsv/code-spire#749), and that did not run live.
- **The way back to one host.**
- **A model.** The agent was a stand-in.
- **The words on the screen.** They were read from the API and not in a browser.
- **A check on the other host while both hosts work.** The one of case 4 came when the run worker of B was stopped.
- **A wrong host that the broker chose.** In case 10 a person copied the command.
- **The wait of two hours** before the statements for a lost host. The publication of case 11 ended after 44 minutes, because the times were set shorter.
- **A review, a reply, a specification, a plan and a `/fix`** on a lost host.
- **That a run of the other host stays off the list.** A had no run at work at that moment.

## What stays

The tickets and pull requests of the test are closed and its branches are deleted. The two hosts, the registry and the store are stopped and not deleted.

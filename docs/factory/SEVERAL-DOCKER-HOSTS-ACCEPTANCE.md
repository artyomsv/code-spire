# Two Docker hosts: acceptance record

Two hosts with Docker share the factory work of one installation, and a build is checked and delivered by a host that can read it. This record holds
the live proof of artyomsv/code-spire#680, part of artyomsv/code-spire#666.

The checks ran from 2026-12-25, 22:52 UTC, to 2026-12-26, about 02:30 UTC, on the operator's machine. All times are UTC. **All 12 cases passed.** Case 1 found one fault in the guide. **One statement for a host that
never comes back failed as the guide had it,** and worked after a repair.

**A second run on 2026-12-26 repeated cases 4, 8, 9, 11 and 12 on newer code, and all five passed** ("The second run", below).

- **Code:** commit `632d3bc82` of the branch for the first run and for this table. Code of the run worker changed after it (artyomsv/code-spire#762, artyomsv/code-spire#764, artyomsv/code-spire#765). So cases 4, 8, 9, 11 and 12 ran again on commit `34e62e63f`. **The other cases did not run again.**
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

## The second run

On 2026-12-26, 16:44 to 19:02 UTC, on commit `34e62e63f`: two new hosts with the same set-up, an empty database, the same stand-in agent. The gateway and the review worker were the images of v0.6.0; no case uses them.

| Case | Result | What was seen |
|---|---|---|
| 4 | Passed | A checked and delivered the build of B (ticket 386, pull request 388) while B was stopped. It never waited for its host. Nothing was left on A or B. |
| 8 | Passed | The delivery of ticket 390 waited 5 min 26 s with `build_host_away` and no permit; the host wait was 2 minutes. The bell had `WORK_DELIVERY_HOST_AWAY`. 36 s after the start of B it had its permit, and B delivered it (pull request 392). |
| 9 | Passed | A released its own stopped build 393 only. The build 394 of B stayed with its two volumes for 8 min 53 s more, until B got the short retention too and released it itself. |
| 11 | Passed | B was killed with the permit of a build of A (ticket 402), one second after its publisher had started. The item stopped about 5 minutes after the permit with `publication_permit_expired`. A ended the publication 44 min 1 s after the permit ("it may have pushed"), then removed the build and the object, and never started a publisher. B removed its dead publisher and the guest row 27 s after it was back. No branch was on the forge. |
| 12, first way | Passed | The warning has seven statements now, and they were equal to those of the guide. The check of 396 ended as "could not run" after the host wait. After the statements both builds were delivered under the new name within 47 s (pull requests 397 and 398). |
| 12, second way | Passed | Back on its old name, the run worker named the build of ticket 399 at its first cleanup. The check ran with no SQL, and the build was delivered (pull request 400). |
| The guide, step 3 with `stop orchestrator run-worker` | Passed | No other restart. Both parts were newer than the broker, both partitions were read, and case 4 passed before anything else was restarted. |
| The new query of step 5 | Passed | Two rows. The old query still had a third one. |
| The way back to one host | Passed | With its build lane off, B still delivered its last build. After the `up -d` without `compose.shared.yml` the two ports were gone, one run worker read both partitions, and it delivered two older tickets and a new one. The rules and the `.env` were deleted by hand, without systemd. |
| Two run workers with two names on one Docker daemon | Passed | `pg_locks` showed for both workers the lock with their own name (`held-build-on:`) and the same lock of the daemon (`held-build-in:`), for a use and for a removal. A session of the test held the lock of the daemon, so that they could be seen. Each build was checked by the other worker, and nothing was left. |

Two things were seen on the way:

- **With an S3 store and both hosts at work,** a build of A was checked on B, and a build of B was delivered by A. Nobody forced it.
- **One warning,** `published workspace cleanup deferred`: Docker refused the removal of a container of ticket 409 with a conflict. The build was recorded as released half a second later, and nothing was left. The cause was not looked for.

## Faults found

1. **Step 5 of the guide said "You must see two rows", and there was one more.** It had 0 slots, no partition and an old `seen_at`. Step 3 makes the broker new, so the old run worker cannot send its last status, and its row
   stays up to 24 hours. *Repaired in the guide:* the query reads only rows of the last 90 seconds, and the text says what an old row is. The new query passed in the second run.
2. **The `ui` container read `unhealthy` and served the page.** Its check calls `localhost`, which is `::1` in this Docker 29, and nginx listens on IPv4 only. It is not a fault of artyomsv/code-spire#680.
   *Repaired after this run:* the check calls `127.0.0.1`. In the second run the container read `healthy`.

3. **The statement that ends a run of a lost host failed:** `relation "work_phase_attempt" does not exist`. A trigger on the status of `factory_run` (V154) names its tables without a schema. The service has `orchestrator` in its search path, and
   the `psql` of the guide does not. *Repaired:* the guide sets the search path first, and that was tried here on this run. A test now runs the statements of the guide as `psql` does.
   The cure at the root would be a trigger function with a search path of its own. It needs a migration and was not made.

**Seen on the way:** `spire-drain` ends with 2 ("the run worker did not answer") in the first minute after a start. Its table of exit codes says so, and the guide for the second host does not.

## The check of the shared address

On 2026-12-26 at 20:13 UTC, on one of the two hosts, with the Compose files and `deploy/shared-address.sh` of commit `e7e9d70a1` (Docker 29.10.2, Compose 5.8.1). A watch looked at the ports during each `up -d`; with the older file and `0.0.0.0` it saw both ports open.

- With the good address the broker and the database started, and the two ports were on that address only.
- With `0.0.0.0`, with a public address of a documentation range, and with a value of the shell that differs from `deploy/.env`, neither of the two started and no port opened. This was so with new containers and with the two already at work: then Compose removes the old containers first, and both are down until the address is right. An empty value stops Compose before that.
- The check alone changed nothing that was running. Without `compose.shared.yml` there was no check and no new port.
- The check changed after that and ran again at commit `b7847fadf`. On a Docker service with `userns-remap` it read a `deploy/.env` of mode 0600 with its new line `userns_mode: host`, and refused without it. On the normal one a good address passed, and `0.0.0.0` opened no port.
- A word in place of the address: the check never printed it. Compose did, on the terminal and before the check: `invalid IP address: ...`. It was in no container log.
- `up -d --no-deps redpanda postgres` skipped the check and opened both ports on every address. The guide now warns of it.

## What the proof did not cover

- **WireGuard, `ufw` and a real virtual machine.** Both hosts were on one PC.
- **systemd.** The unit `spire-ports.service`, its order before Docker, `wg-quick@wg0` and the Docker lines of step 2, point 6, did not run.
- **Later changes that no case reached, also not in the second run:** the repeated tries and the give-back of a permit (artyomsv/code-spire#762); a build without a host, and a name that comes during a takeover (artyomsv/code-spire#764); a third permit after an older publisher; a takeover of a delivery of an older run worker (artyomsv/code-spire#765); and all that the review of artyomsv/code-spire#766 changed after commit `34e62e63f`: the send that an answer names, the numbers of the places, and the second look after a fault of the database. So the give-back of case 10 ran live only as it was at `632d3bc82`.
- **The steps of the guide that changed after both runs.** docs/UNVERIFIED.md, "The host of a finished build", names each one.
- **A removal by one of two workers on one daemon that waits for a use by the other one.** The session of the test was what they waited for.
- **The end of the way back:** `systemctl disable` and the Docker lines of step 2, point 6. S3 was not selected there.
- **A model.** The agent was a stand-in.
- **The words on the screen.** They were read from the API and not in a browser.
- **A wrong host that the broker chose.** In case 10 a person copied the command.
- **The wait of two hours** before the statements for a lost host. The publication of case 11 ended after 44 minutes, because the times were set shorter. So it was in the second run.
- **A review, a reply, a specification, a plan and a `/fix`** on a lost host.
- **That a run of the other host stays off the list.** A had no run at work at that moment.

## What stays

The tickets and pull requests of the test are closed and its branches are deleted. The two hosts, the registry and the store of the second run are stopped and not deleted. Those of the first run are gone. **The database of the second run is for commit `34e62e63f` only.** The migrations V184 and V185 changed in place after it, so a repeat on newer code needs a new database.

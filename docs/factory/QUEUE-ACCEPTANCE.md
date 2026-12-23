# Work waits for a build slot: acceptance record

Factory work waits in the database until a run worker has a free build slot, goes in a fair order, and the screens say
where each item stands. This record holds the live proof of artyomsv/code-spire#671 and artyomsv/code-spire#672, part 2
of artyomsv/code-spire#666 (ADR-050, amended 2026-12-23).

The checks ran on 2026-12-23, 12:17 to 14:07 UTC, on the operator's machine. **They found one fault that mattered**: a
check could wait behind a new build. It is repaired and tested in CI, and the repair has not run live.

- **Cluster:** an own kind cluster (one node, Calico, 8 cores), made for the test and deleted after it.
- **Images:** those that CI built from master `59c686cb` (`sha-59c686c`), installed with the chart of that commit, the run
  worker too. The database had the migrations up to V162.
- **The agent:** a stand-in, a script in the place of the Codex program. It calls no model, waits, writes one TEST file and
  reports two tokens. A build took about 2 minutes.
- **The harness key** was a text that is no key. It was written straight into the test's own database, because the app
  refuses a false key. All other setup went through the API.
- **The items:** tickets of artyomsv/spire-test and artyomsv/spire-test-2 whose titles start with `TEST`, preparation
  `composed`, reviews and land switched off.
- **The measurement:** one browser page, opened once, and the raw rows of the database were read every half second. A
  separate script worked out the line from the raw rows and compared it with the screen.

| Check | Result | What was seen |
|---|---|---|
| Two repositories, 3 tickets each, 2 slots, done twice | Passed, with fault 1 | Never more than 2 slots in use. Ticket 225 of artyomsv/spire-test went before the older ticket 3 of artyomsv/spire-test-2, because that repository held a slot. All 6 items reached a draft pull request, both times. |
| One slot, 3 tickets | Passed, with fault 1 | The builds went one after the other, in the order of the tickets. |
| The place on the screen | Passed | "Waiting for a slot, 3rd of 4" and the head of the list changed with no reload. |
| The worker restarts, 1 build runs and 2 wait | Passed | The new worker was ready after 21 s. Both waiting builds kept their place and were sent once. The build that ran was lost, as designed: `failed`, `SALVAGE_FAILED`. It held the only slot for 10 min 38 s after the restart. |
| The worker is stopped | Passed | No slots at once. The list, the item ("Waiting for a run worker, 1st of 2") and the bell said so. When a worker came back, both builds were sent within 8 s with no click, and the bell row went away. |
| The worker dies without a word | Passed | Its slots were gone 90 s after its last report. A ticket then waited, and ran when a worker came back. |
| Two orchestrators | Passed | 6 tickets, 6 builds, 6 checks, none twice, never more than 2 in use. The chart has no value for a second one; it was scaled by hand. |

Together 27 builds: 26 were delivered as draft pull requests, and one was lost by the restart. All 26 checks passed.

**The screen against the database:** 140 states agree. Thirteen do not, and none is a wrong place. Twelve are the first half
second of a new row, whose ticket number was not loaded yet. One was true for about half a second between two reads.

## Faults found

1. **A check could wait behind a new build.** 6 of the 26 checks did, for 8 s to 3 minutes. A build gave its slot back when it
   ended, and the row of its check came 1 to 2 s later. A pass in between gave the slot to the next build. With one slot
   and builds of an hour, a finished build would have waited about an hour. *Fixed after the proof, not live-proven:* a
   build keeps its slot until its result is applied, for 2 minutes at most, and a claim looks again at what waits.
2. **Two workers count together for a moment at a rolling restart.** For 1.3 s there were 2 slots where one was set, until the
   old worker reported 0. No build was sent in that time. *Not fixed:* one build too many would wait in Kafka
   (docs/UNVERIFIED.md).
3. **A warning about a check that was applied correctly**, twice: `matches no open verify attempt; ignored`. *Fixed:* a result
   that was applied already is no longer a warning.

**Not a fault:** a new work source reads all old tickets first. The test repository has many, so its new tickets were
seen after about 4 minutes, and later ones after 1 to 6 minutes.

## What the proof did not cover

- **A model.** Each agent was a script.
- **Specifications and plans, later plan steps, retries, land fixes and review fixes** in the line. The rule that lets a long
  wait move up every 30 minutes. A `/fix` beside the line.
- **A failed or a stopped build** while others wait.
- **Two run workers** for longer than a restart, and which of two orchestrators sent each build.
- **The upgrade from v0.4.0.** The cluster was new.
- **Docker, DOKS and the home cluster.** Everything ran on one kind node.

## What stays

The tickets and the pull requests are closed, and their branches and the test's label are deleted. The cluster, its volumes and
the test's keys are removed. A README stays in artyomsv/spire-test-2.

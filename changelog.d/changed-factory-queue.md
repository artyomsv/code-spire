---
headline: Builds wait for a free slot in a fair order, and repositories take turns
refs: artyomsv/code-spire#671
---
- Work for the run worker now waits until a build slot is free. A check goes first, then a build that continues an item,
  then a first build, then a specification or a plan. Inside each kind the repository with the fewest runs in hand goes
  first. Work that waits moves up one kind every 30 minutes. A `/fix` and a run that you start by hand are still sent at once.
- The bell says when work waits and no run worker with a build slot has reported for 90 seconds. It also names a run that is
  still open 90 minutes after its agent started, or after its own start when no agent did; that run no longer counts
  against the slots (`SPIRE_FACTORY_SLOT_HOLD_LIMIT`, chart value `factory.slotHoldLimit`).
- A build that is lost when its run worker restarts keeps its slot until the app notices the loss. On Kubernetes that takes
  about 10 to 15 minutes by default. On Docker it can take longer, while the agent of that build still runs.
- The time limit of a check counts from the moment it is sent, so a check that waited long is not ended early.
- Upgrading: update the orchestrator before the run worker, then update every run worker in one go. A worker of an older version does
  not report its slots. Once a new one has reported, the slots of an older one do not count, and work can wait although that
  one is free. To go back to an older run worker, stop the new one, wait until the orchestrator has read its last
  message, empty the table `orchestrator.run_worker`, and check after a minute that it is still empty. The commands and the
  whole order are in `docs/HISTORY.md`, "Upgrading from v0.4.0".

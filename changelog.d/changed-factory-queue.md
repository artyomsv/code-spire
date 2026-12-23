---
headline: Builds wait for a free slot in a fair order, so one repository no longer holds back the others
refs: artyomsv/code-spire#671
---
- Work for the run worker now waits until a build slot is free. A check goes first, then a build that continues an item,
  then a first build, then a specification or a plan. Repositories take turns, and work that waits moves up every
  30 minutes. A `/fix` and a run that you start by hand are still sent at once.
- The bell says when work waits and no run worker with a build slot is running. It also names a run that has not ended
  after 90 minutes; that run no longer counts against the slots (`SPIRE_FACTORY_SLOT_HOLD_LIMIT`, chart value
  `factory.slotHoldLimit`).
- The time limit of a check counts from the moment it is sent, so a check that waited long is not ended early.
- Upgrading: update the orchestrator before the run worker, then update every run worker. A worker of an older version
  is not counted beside a new one. Before you go back to an older run worker, empty the table `orchestrator.run_worker`.

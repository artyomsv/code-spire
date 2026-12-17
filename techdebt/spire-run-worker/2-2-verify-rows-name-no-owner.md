# A verify row names no owner, so two workers end each other's verifies

| Field | Value |
|-------|-------|
| Criticality | High |
| Complexity | Small |
| Location | `spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java` (`running`), `WorkVerifyWorker.recover` |
| Found during | design check of the factory on Kubernetes, step 1 |
| Date | 2026-12-17 |

## Issue

Every 5 seconds `recover` ends each `running` row of `runworker.work_verify` that is not in its own memory as "could not
run". The row does not say which worker runs it. With two run workers on one database, each ends the other's live verifies.

## Risks

A verify that would pass becomes unverified and opens a gate for a person. `SPIRE_RUN_BUILD_LANE=off` closes the case of a
Kubernetes worker beside a Docker one. Two Docker workers still have it.

## Suggested Solutions

Write the worker's instance id on the claim, and let `recover` judge only its own rows and rows whose owner's lease is
stale. This is planned for step 7 of the factory on Kubernetes (docs/factory/ROADMAP.md, M5).

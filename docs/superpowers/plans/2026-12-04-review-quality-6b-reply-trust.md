# Review quality 6b: thread replies count only from people with push access

> Executed natively. Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §4 ("Prior threads with
> replies"). Part of #391. Follows 6a (#493); 6c is the harness wall clock.

**Goal:** a re-review (API reconcile and harness RECONCILE) weighs a prior finding's thread reply only when its author
has push access to the repository; the bot never counts. Any other reply is replaced by one fixed line.

**Today:** both paths already fetch every prior thread (`ReconcileSteps.transcripts`) and show every reply, from
anyone, as `[reviewer] …`. A "won't fix" from a drive-by commenter can talk the model into resolving a finding.

## Tasks

1. `ThreadMessage.authorId` (the stable provider id: GitHub `user.id`, GitLab `author.id`, Bitbucket `account_id`),
   filled by each forge's thread read; a 3-argument constructor keeps old call sites (no id, never trusted).
2. `WorkerScmClients.Clients.permissions`: the forge's `RepositoryPermissionSource` built with the review's own SCM
   credential; the stub and every 2-argument construction answer unknown.
3. `ReplyTrust`: per review, each distinct author measured once, at most 10; CAN_PUSH keeps the reply; CANNOT_PUSH,
   UNKNOWN, no id, a failed read and authors past the cap are replaced by the fixed `LEFT_OUT` line; the bot's own
   messages stay unmeasured.
4. `ReconcileSteps.transcripts(Clients, …)` applies it; both the API reconcile and the harness prepare call it.

## Rulings

- Ruling: push access is measured in the review worker with the review's SCM credential, not by the orchestrator's
  `LinkAuthorTrust` — the worker already holds the thread and the credential, and a round trip for a context filter
  would add a command pair. Cost if wrong: the operator's ALLOW/DENY overrides (which gate /fix) do not apply to
  replies; an ALLOW-listed person without push access has their reply left out (the safe direction), and a
  DENY-listed person with push access has it kept (they can push the change anyway).
- Ruling: the review pass (not the reconcile) still sees prior findings without replies, as today; the reconcile is
  where a prior finding is judged.

## Worked if

On the set's multi-round PRs, a finding answered "won't fix" by a maintainer is not re-raised, and one answered by a
non-collaborator is.

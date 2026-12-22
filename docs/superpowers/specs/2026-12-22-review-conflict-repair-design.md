# Conflict repair in the review step

Issue: artyomsv/code-spire#664. Status: approved 2026-12-22.

## Why

GitHub runs no `pull_request` workflow on a pull request that conflicts with its base. A factory item in review then
waits for checks that never start, and never reaches land, where a conflict is already repaired. Items built side by
side make this the normal case: the first merge makes the others conflict.

## Goals

- With Review `auto`, a conflicting factory pull request gets one repair per head before its review waits for checks.
- Failed checks and a conflict on one head are one batch.
- A repair that cannot finish, or an item limit, hands the item over with a reason that names the conflict.
- With another Review mode, and for a pull request that is not the factory's, the wait names the conflict.
- An item that already waits is picked up without a new event.

## Not goals

- Preventing conflicts between items built at the same time.
- A repair for repositories that start reviews at once: their review runs, and land repairs the conflict.
- Another rule for the 60-minute timeout. It stays as it is for every pull request.

## Approaches

1. **The review wait reads the conflict and stores it on its row (chosen).** The wait already reads the pull request
   from GitHub on a webhook, after 60 s and every 5 minutes. The item sweep reads the stored answer from our database.
2. The item sweep asks GitHub itself. Rejected: it runs every 5 seconds, so it spends the API quota.
3. Skip the wait and let land repair it. Rejected: land needs a completed review, which is what is missing.

## Design

- **Read.** The rollup query of `GitHubRollupChecks` also asks for `mergeable`. `CONFLICTING` is `mergeable=false` with
  state `dirty`; `UNKNOWN` is null, and means "not known yet". The REST fallback already carries both fields.
  `ChecksVerdict` carries the conflict and the base commit it was read against.
- **Store.** `review_checks_wait` keeps whether the waited head conflicts. An unknown or failed read keeps the last
  answer. A change tells the open lists.
- **Repair.** The item sweep offers an item whose review waits on a conflicting head, or was skipped for failed checks,
  to the existing check repair queue. The repair reads the forge again before the locks, and checks every fact again
  under them, as a check repair does today. One batch per item, generation and head (the unique key of V152).
- **Batch.** A conflict is a new target kind, `conflict`; failed checks with a conflict stay kind `checks`. Either one
  stores the base commit, which the run gets as its merged base, as a land fix does. The prompt names that commit
  and never the branch, whose name a person chose: merge it, resolve, commit the merge.
- **Unread logs.** With a conflict, failed checks whose logs name no cause do not hand the item over: the conflict
  repair starts, and its push gets a new CI run.
- **Hand-off.** The fixer reports a conflict it cannot resolve as `LEFT T<n>: reason`, with the conflict's own
  number (the last of the batch); nothing is pushed. New reasons name
  the conflict: one for a conflict left or not reported, one for a failed run, one for an item limit.
- **Wait text.** The item's wait reason and the review's status words say that the pull request conflicts.

## Left to the builder

Names of columns and reasons, and the exact words on screen.

## Proof

Tests: one repair per head; both problems in one batch; a limit hands over and names the conflict; the wait names the
conflict; an unknown answer starts nothing. Live, after the release: the items of artyomsv/code-spire#641,
artyomsv/code-spire#642 and artyomsv/code-spire#646 reach their review with no repair by hand.

# Review quality 6c: a harness review's wall clock scales with its diff

> Executed natively. Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §5. Part of #391. Follows 6a
> (#493) and 6b (#494).

**Goal:** a harness review of a large change gets more than today's flat 900 s, up to a configured ceiling, without
false "stuck" alerts and without breaking the run worker's own bounds.

## Tasks

1. V127: `review_status.diff_commit`, `diff_bytes`, `diff_truncated`.
2. `ResultSaga` keeps `DiffFetched`'s size per commit (`ReviewProjection.setDiffSize`).
3. `ReviewWallClock.seconds(size, base, max)`: base + 3 s per KiB, ceiling; truncated → ceiling; unknown → base.
4. `FactoryConfig.reviewWallClockMaxSeconds` (default 1800); startup refuses one below the base or above
   `wall-clock-seconds`.
5. `HarnessReviewLaunch` asks `ReviewRunWallClock.forHead` and puts it on `ReviewRunRequest.wallClockSeconds`;
   `ReviewRunDispatch` uses it (0 → base, so reply runs are unchanged).
6. REVIEW_STUCK skips a review with a REVIEW or RECONCILE `factory_run` in flight (no `ended_at`) started within its
   own `wall_clock_seconds` (written with the admitted row; 1800 for an older row) plus 10 minutes. Review of PR #495 replaced a written deadline column: the run row is written at admission
   before publication and ends with the run, so neither a crash nor an earlier round can leave a wrong deadline.

## Rulings

- Ruling: the default ceiling is 1800 s, the run worker's `max-wall-clock-seconds`. A higher one also needs that cap
  and, on Kubernetes, the ack age raised (the review lane has 120 s of headroom at 1800); documented, not changed.
- Ruling: Claude Code keeps refusing a thinking level. Nothing measured shows CLI 2.1.319 accepts one; the spec says to
  document, not work around.
- Ruling: the size is the worker's approximate byte count (hunk lines); no line count exists on the wire, and bytes
  track reading effort well enough.

## Worked if

No timeout on the three largest PRs in the evaluation set.

# Remove the round limit hold's leftovers one release after 2026-12-16

| Field | Value |
|-------|-------|
| Criticality | Low |
| Complexity | Small |
| Location | `spire-orchestrator/.../pipeline/ReviewPostSettings.java` (`oldWorkerHold`), `ReviewVerdictDecision.holdForRoundLimit`, `PreferenceFilter.hideListed`, `spire-contract/.../review/ReviewResult.java` (`limitHeld`), V138 columns `round_limit_head` and `round_limit_raised_at` |
| Found during | The round limit design, docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4 |
| Date | 2026-12-16 |

## Issue

The round limit no longer holds anything, but three things stay for one release so an upgrade is safe:

- The orchestrator turns an older review worker's `limitHeld` above 0 into a Comment with `round_limit`
  (`ReviewPostSettings.oldWorkerHold`, `ReviewVerdictDecision.holdForRoundLimit`), and `PreferenceFilter` still lowers
  `limitHeld` for a listed finding it hides. Such a held post also marks its head in `round_limit_head`
  (`ReviewRoundState.markOlderWorkerHold`), and a factory land waits on it (`WorkReview`, `review_round_limit`).
- `ReviewResult.limitHeld` stays on the wire; today's worker writes 0.
- V144 cleared the columns `round_limit_head` and `round_limit_raised_at`; only the older worker's hold above uses
  `round_limit_head`.

## Risks

None while they stay, beyond dead code a reader may take as live. Dropping the columns before every orchestrator from
before this change is gone breaks that orchestrator's `resetRounds`.

## Suggested Solutions

In the release after the one that carries V144: remove the guard, `holdForRoundLimit`, `REASON_ROUND_LIMIT`, the
`PreferenceFilter` adjustment, `ReviewRoundState`'s three older-worker methods, `OlderWorkerHold`, its `ResultSaga` call and the
`WorkReview` wait; mark `limitHeld` unused in `ReviewResult`'s javadoc (keep the component for old stored
results); add a migration that drops the two columns. The `review_round_limit` text in `spire-ui`'s `workReasons.ts`
stays as long as work items written before 2026-12-16 are shown.

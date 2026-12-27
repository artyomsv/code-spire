# Plan: check repair evidence

Design: [2026-12-22-check-repair-evidence-design.md](../specs/2026-12-22-check-repair-evidence-design.md).
Ref artyomsv/code-spire#663. Success check: CI is green, and the two log shapes of the ticket give a target in
`WorkReviewChecksTest`.

1. **Contract.** `CheckAnnotation`, `DiffSource.fetchCheckAnnotations`, `FailedCheck.runRef`, and the hand-off reason
   `review_fix_checks_unlocated` in `WorkReviewFixLifecycle`. Test: `WorkReviewFixDecisionTest`.
2. **GitHub.** `GitHubCiReads.annotations`, `GitHubDiffSource`, and `runRef` in `GitHubCheckReduction.failedRun` (REST and
   rollup share it). `RetryingDiffSource` delegates. Tests: `GitHubCiReadsTest`, `GitHubRollupChecksTest`.
3. **Reader.** `CheckDiagnostics`: the wider tail, failed steps, annotation places, one merge. `WorkReviewCheckRead`: both reads
   in the budget, `UNLOCATED` against `INSUFFICIENT`. Tests: `WorkReviewChecksTest` with a Vitest log with a DOM dump and a
   Gradle compile error followed by the epilogue and cleanup.
4. **Decision.** `WorkReviewFixes.checks` picks the reason. Tests: `WorkReviewCheckHandoffIT`, `WorkReviewCheckLoopIT`.
5. **Dashboard.** Both sentences in `reviewFixReasons.ts`. Test: `workReasons.test.ts`.
6. **Limit and warning.** `CheckLogLimit` and its endpoint, `LogTail.totalBytes`, `CheckLogNotice` with V157, the field in
   Settings → General and the warning in `ReviewFixRounds`. Tests beside each.
7. **Docs.** `CONTRACT.md`, `HISTORY.md`, `UNVERIFIED.md`, a changelog fragment.

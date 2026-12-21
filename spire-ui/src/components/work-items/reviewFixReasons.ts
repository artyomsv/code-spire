/** Why the review fix loop waits or handed an item over, in the operator's words (artyomsv/code-spire#623). */
export const REVIEW_FIX_REASONS: Record<string, string> = {
  review_fix_requested: 'The review holds the pull request, so the factory fixes its findings on the same pull request. The review runs again on the fix.',
  review_fix_findings_left: 'The fixer judged a finding that blocks approval wrong and left it, so nothing was pushed. Read its reasons under Review. Fix the finding by hand, or stop the item.',
  review_fix_run_failed: 'The build that was fixing the review findings failed, so nothing was pushed. Look at its run. Fix the findings by hand, or stop the item.',
  review_fix_stopped: 'The review fix stopped before the review of its push; the review step names why. Fix the findings by hand, or stop the item.',
  review_fix_waits_for_manual_fix: 'A /fix run a person started on this pull request has not finished. The factory fixes the review only after it, so the two never push at once.',
  review_fix_manual_fix_pushed: 'A /fix run a person started pushed to this pull request while the factory waited, so the factory no longer fixes it. Finish it by hand, or stop the item.',
  review_fix_item_limit_reached: 'Another review fix would go over a limit of this item. Raise the limit and recheck, fix the findings by hand, or stop the item.',
  review_fix_stopped_by_operator: 'An operator stopped this item while the factory fixed its review findings. The pull request stays open.',
  readmission_review_fix_pending: 'This item is fixing its review findings, or was handed to you from that, with its pull request still open, so re-admitting or resuming would build a second one. Recheck it or stop it instead.',
};

/** Why the review fix loop hands an item to the operator. workReasons.test.ts reads WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS. */
export const REVIEW_FIX_HANDOFF_REASONS: readonly string[] = ['review_fix_findings_left', 'review_fix_run_failed', 'review_fix_stopped',
  'review_fix_item_limit_reached', 'review_fix_manual_fix_pushed'];

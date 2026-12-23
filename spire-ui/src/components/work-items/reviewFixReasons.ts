/** Why the review fix loop waits or handed an item over, in the operator's words (artyomsv/code-spire#623). */
export const REVIEW_FIX_REASONS: Record<string, string> = {
  review_fix_conflict_left: 'The pull request still conflicts with its base branch. The fixer left a problem open or did not report on its work, so nothing was pushed. See what it left under Review. Resolve the conflict and what is left by hand, or stop the item.',
<<<<<<< HEAD
  review_fix_conflict_run_failed: 'The pull request conflicts with its base branch, and the run that had to resolve the conflict failed. Inspect the run. If the push gate refused it, Recheck and resume can start a new repair within the item limits.',
=======
  review_fix_conflict_run_failed: 'The pull request conflicts with its base branch, and the run that had to resolve the conflict failed. Nothing was pushed. Inspect the run, then recheck to try again, resolve the conflict by hand or stop the item.',
  review_fix_merge_missing: 'The pull request conflicts with its base branch, and the repair did not finish the merge. Nothing was pushed. Inspect the run for a missing base commit or files with conflict marks. Recheck to try again, resolve the conflict by hand or stop the item.',
  review_fix_protected_paths: 'The repair changed protected files, so nothing was pushed. The files are listed under Review. If the repair had to merge the base branch, recheck to try again. Otherwise finish by hand or stop the item.',
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
  review_fix_conflict_already_tried: 'The pull request conflicts with its base branch, and the factory already attempted a repair on this commit. Resolve the conflict by hand, or stop the item.',
  review_fix_conflict_limit_reached: 'The pull request conflicts with its base branch, and a repair would go over a limit of this item. See the limit under Review. Raise it and recheck, resolve the conflict by hand or stop the item.',
  review_fix_push_again: 'The factory is checking the branch and trying to deliver the finished repair again.',
  publication_unavailable: 'This repair is no longer available to push under the current conditions. Check the latest item and review.',
  review_fix_requested: 'The factory is repairing a merge conflict, failed checks or review findings on this pull request. Review runs again after the push.',
  review_fix_findings_left: 'The fixer judged a finding that blocks approval wrong and left it, so nothing was pushed. Read its reasons under Review. Fix the finding by hand, or stop the item.',
  review_fix_already_made: 'The factory already attempted a repair on this commit. Repair the branch by hand or stop the item.',
  review_fix_checks_insufficient: 'CI failed, but the factory could not read every failed check: a read of the checks, logs or annotations was refused or did not finish, a check did not say how it ended, or more than 12 checks failed. Look at the checks on the pull request and at what the reviewer account may read, then recheck or stop the item.',
  review_fix_checks_unlocated: 'CI failed. The factory read the end of the log and the annotations of every failed check that has them, but none names a file and line or a test. Access is not the problem. If a warning under Review says a log is over a limit below 4096 KiB, raise the limit and recheck. Open the failed jobs, then repair the branch by hand or stop the item.',
  review_fix_checks_left: 'The fixer left a failed check unresolved. Nothing was pushed. See the check numbers under Review, then repair the branch by hand or stop the item.',
  review_fix_checks_unreported: 'The fixer did not report which failed checks it repaired. Nothing was pushed. Inspect the run, then repair the branch by hand or stop the item.',
  review_fix_run_failed: 'The repair run failed. Inspect the run. If the push gate refused it, Recheck and resume can start a new repair within the item limits.',
  review_fix_forge_refused: 'The forge refused the repair push. Check the pull request head and branch permissions before continuing.',
  review_fix_publication_failed: 'Publication of the repair failed. Check the run and the current pull request head before continuing.',
  review_fix_stopped: 'The repair stopped. Check the run and the current pull request head, then finish by hand or stop the item.',
  review_fix_waits_for_manual_fix: 'A /fix run a person started on this pull request has not finished. The factory fixes the review only after it, so the two never push at once.',
  review_fix_manual_fix_pushed: 'A /fix run a person started pushed to this pull request while the factory waited, so the factory no longer fixes it. Finish it by hand, or stop the item.',
  review_fix_item_limit_reached: 'Another review fix would go over a limit of this item. See the limit under Review. Raise it and recheck, finish by hand or stop the item.',
  review_fix_stopped_by_operator: 'An operator stopped this item during review repair. The pull request stays open.',
  readmission_review_fix_pending: 'The pull request is still open after a repair request or hand-off. Re-admitting or resuming would build a second one. Recheck it or stop it instead.',
};

/** Why the review fix loop hands an item to the operator. workReasons.test.ts reads WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS. */
export const REVIEW_FIX_HANDOFF_REASONS: readonly string[] = ['review_fix_forge_refused', 'review_fix_publication_failed', 'review_fix_findings_left', 'review_fix_run_failed', 'review_fix_stopped',
  'review_fix_already_made', 'review_fix_checks_insufficient', 'review_fix_checks_unlocated', 'review_fix_checks_left', 'review_fix_checks_unreported', 'review_fix_item_limit_reached', 'review_fix_manual_fix_pushed',
  'review_fix_conflict_left', 'review_fix_conflict_run_failed', 'review_fix_conflict_already_tried', 'review_fix_conflict_limit_reached',
  'review_fix_protected_paths', 'review_fix_merge_missing'];

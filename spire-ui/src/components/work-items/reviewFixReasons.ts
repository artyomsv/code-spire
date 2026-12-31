/** Why the review fix loop waits or handed an item over, in the operator's words (artyomsv/code-spire#623). */
export const REVIEW_FIX_REASONS: Record<string, string> = {
  review_fix_conflict_left: 'The pull request still conflicts with its base branch. The fixer left a problem open or did not report on its work, so nothing was pushed. See what it left under Review. Resolve the conflict and what is left by hand, or stop the item.',
  review_fix_conflict_run_failed: 'The pull request conflicts with its base branch, and the run that had to resolve the conflict failed. Nothing was pushed. Inspect the run, then recheck to try again, resolve the conflict by hand or stop the item.',
  review_fix_merge_missing: 'The repair did not finish the merge with the pinned base commit. Nothing was pushed. Inspect the run for a missing base commit or remaining conflict markers. Recheck to try again or stop the item.',
  review_fix_protected_paths: 'The repair changed protected files, so nothing was pushed. The files are listed under Review. If the repair had to merge the base branch, recheck to try again. Otherwise finish by hand or stop the item.',
  review_fix_conflict_already_tried: 'The factory already tried to merge the base branch into this commit, and it did not succeed. Resolve the conflict by hand, or stop the item.',
  review_fix_conflict_limit_reached: 'The pull request conflicts with its base branch, and a repair would go over a limit of this item. An admin can use Raise limits to go on. Otherwise resolve the conflict by hand or stop the item.',
  review_fix_push_again: 'The factory is checking the branch and trying to deliver the finished repair again.',
  publication_unavailable: 'This repair is no longer available to push under the current conditions. Check the latest item and review.',
  review_fix_requested: 'The factory is repairing a merge conflict, failed checks or review findings on this pull request. Review runs again after the push.',
  review_fix_findings_left: 'The fixer judged a finding that blocks approval wrong and left it, so nothing was pushed. Read its reasons under Review. Fix the finding by hand, or stop the item.',
  review_fix_already_made: 'The factory already made its one repair on this commit. See the round under Review. Repair the branch by hand or stop the item.',
  review_fix_checks_insufficient: 'CI failed, but the factory could not read every failed check: a read of the checks, logs or annotations was refused or did not finish, a check did not say how it ended, or more than 12 checks failed. Look at the checks on the pull request and at what the reviewer account may read, then recheck or stop the item.',
  review_fix_checks_external: 'Only CI infrastructure failures remain. No repair started. Investigate the failed checks, then recheck the item or stop it.',
  review_fix_checks_unlocated: 'CI failed. The factory read the end of the log and the annotations of every failed check that has them, but none names a file and line or a test. Access is not the problem. If a warning under Review says a log is over a limit below 4096 KiB, raise the limit and recheck. Open the failed jobs, then repair the branch by hand or stop the item.',
  review_fix_checks_rerun_refused: 'GitHub refused at least one request to run failed checks again. Check that the token of the factory account is valid and has the permission "Actions: Read and write", or run the failed checks again by hand. Then recheck, or stop the item.',
  review_fix_checks_not_restarted: 'The checks of this commit pass now, but the review did not start again by itself. Check under Settings → General that "Automatic restart" is on for skipped reviews and that Observe mode is off, and check the reviewer account of the repository. Then recheck, or run the review again from Code reviews.',
  review_fix_checks_left: 'The fixer left a failed check unresolved. Nothing was pushed. See the check numbers under Review. If a log was cut short, raise the CI log limit. With automatic review,'
    + ' Recheck and resume can reassess the checks if the pull request is still open on this commit and item limits allow it.'
    + ' This applies when a checkpoint was held back from publication. Without a checkpoint, the factory must verify that publication failed because no checkpoint was found,'
    + ' the complete report matches the unresolved checks, usage is known and nothing was pushed or sent for delivery.'
    + ' Any hold on a run without a checkpoint blocks a retry, including a hold recorded before an upgrade.',
  review_fix_checks_unreported: 'The fixer did not report which failed checks it repaired. Nothing was pushed. Inspect the run, then repair the branch by hand or stop the item.',
  review_fix_run_failed: 'The repair run failed. Inspect the run. If the push gate refused it, Recheck and resume can start a new repair within the item limits.',
  review_fix_forge_refused: 'The forge refused the repair push. Check the pull request head and branch permissions before continuing.',
  review_fix_publication_failed: 'Publication of the repair failed. Check the run and the current pull request head before continuing.',
  review_fix_stopped: 'The repair stopped. Check the run and the current pull request head, then finish by hand or stop the item.',
  review_fix_waits_for_manual_fix: 'A /fix run a person started on this pull request has not finished. The factory fixes the review only after it, so the two never push at once.',
  review_fix_head_moved: 'The pull request moved to a different commit during review. The factory has not verified that commit. Finish by hand or stop the item.',
  review_fix_manual_fix_pushed: 'A /fix run a person started pushed to this pull request while the factory waited, so the factory no longer fixes it. Finish it by hand, or stop the item.',
  review_fix_item_limit_reached: 'Another review fix would go over a limit of this item. An admin can use Raise limits to go on. Otherwise finish by hand or stop the item.',
  review_fix_stopped_by_operator: 'An operator stopped this item during review repair. The pull request stays open.',
  competing_fix: 'Another repair holds this pull request. Wait for it to finish and refresh the preview.',
  fix_context_missing: 'The interrupted repair could not be matched to its targets and pull request. Check the repair history before trying again.',
  readmission_review_fix_pending: 'The pull request is still open after a repair request or hand-off. Readmission would open a second pull request. Only an interrupted fix build can continue.',
};

/** Why a review fix or a land fix stopped, by the note of its hand-off. Only a review round has no note, when its run was cancelled. */
export const FIX_STOP_CAUSES = new Map([
  ['', 'The run was cancelled.'],
  ['publication_failed', 'The push did not succeed.'],
  ['gate_rejected', 'The verify gate was rejected.'],
  ['gate_expired', 'Nobody answered the verify gate in time.'],
]);

/** Why the review fix loop hands an item to the operator. workReasons.test.ts reads WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS. */
export const REVIEW_FIX_HANDOFF_REASONS: readonly string[] = ['review_fix_forge_refused', 'review_fix_publication_failed', 'review_fix_findings_left', 'review_fix_run_failed', 'review_fix_stopped',
  'review_fix_already_made', 'review_fix_checks_insufficient', 'review_fix_checks_unlocated', 'review_fix_checks_external', 'review_fix_checks_rerun_refused', 'review_fix_checks_not_restarted', 'review_fix_checks_left', 'review_fix_checks_unreported', 'review_fix_item_limit_reached', 'review_fix_manual_fix_pushed', 'review_fix_head_moved',
  'review_fix_conflict_left', 'review_fix_conflict_run_failed', 'review_fix_conflict_already_tried', 'review_fix_conflict_limit_reached',
  'review_fix_protected_paths', 'review_fix_merge_missing'];

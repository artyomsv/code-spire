/** The displayed profile can fall back to the admitted profile when no label qualifies now. */
export function landRestriction(policyReason: string, mode?: string): string | null {
  if (policyReason === 'no_eligible_label') return 'No eligible label selects a profile. Restore an allowed label or its mapping before retrying.';
  if (policyReason === 'ceiling_missing') return 'The repository has no policy ceiling. Set one before retrying.';
  if (mode === 'off') return 'Land is off for this item. Enable land approval before retrying.';
  if (mode === 'auto_if_green') return 'Automatic land allows a new decision only after Continue. Otherwise, switch land to approval before retrying.';
  return null;
}

/** Why land waits, merged, stopped or handed an item over, in the operator's words (M4 land). */
export const LAND_REASON_TEXTS: Record<string, string> = {
  landed: 'The pull request was merged, and the item is complete.',
  pr_closed_by_human: 'Someone closed the pull request without merging it, so the item stopped.',
  land_recovery_unavailable: 'This stop has no matching superseded land decision to recover.',
  land_head_moved: 'Check that the pull request is open on the reviewed commit and targets the prepared base branch before retrying land.',
  land_checks_timeout: 'The checks on the pull request did not finish in time, or none succeeded on a commit that the factory did not verify. Look at them on GitHub, then retry land or stop.',
  land_checks_not_code: 'A check failed for a reason a code change cannot fix, such as a cancelled or stale run. Look at it on GitHub, then retry land or stop.',
  land_blocked: 'GitHub requires something only a person can give, such as an approving review or a resolved conversation. The Land step names what was found. Give it on GitHub, then retry land or stop.',
  land_pr_draft: 'The pull request is a draft, so GitHub will not merge it. Mark it ready for review, then retry land or stop.',
  land_merge_refused: 'GitHub refused the merge. Its message is shown with the item; fix the cause, then retry land or stop.',
  land_merge_method_not_allowed: 'This repository does not allow the saved merge method. Choose an allowed one in the land setup, then retry land or stop.',
  land_fix_attempts_exhausted: 'The checks still fail after every fix attempt the land setup allows. Look at them on GitHub, then retry land or stop.',
  land_item_limit_reached: 'Land is waiting at an item limit. An admin can use Raise limits when available, or choose Stop land.',
  land_fix_review_blocked: 'The reviewer found blockers in the fix. Read the review, then retry land or stop.',
  land_checks_failed: 'A check failed on the pull request, so the factory builds a fix on the same pull request. Land waits for your approval again after it.',
  land_conflict: 'The pull request conflicts with its base branch, so the factory merges the base in and resolves the conflicts on the same pull request. Land waits for your approval again after it.',
  land_branch_behind: 'The pull request is behind its base branch, so the factory merges the base in on the same pull request. This does not count as a fix attempt; land waits for your approval again after it.',
  land_fix_run_failed: 'The build that was fixing the pull request failed. Look at its run, then retry land or stop.',
  land_fix_stopped: 'The fix stopped before land could be approved again; the land step names why. Fix the cause, then retry land or stop.',
  retry_land_required: 'Land handed this item to you, so it goes on with Retry land, which records your note, or Stop. Recheck would open land again without either.',
  retry_land_unavailable: 'Retry land requires a hand-off, an open pull request and a policy that permits an explicit land decision. Check the latest item and policy.',
  retry_land_head_unavailable: 'The pull request could not be read on GitHub, so it is unknown whether it still holds the reviewed commit. Nothing changed; try again.',
  land_stopped_by_operator: 'Stopped at land by an operator. The pull request stays open; re-admitting builds the work again on a new pull request.',
  readmission_landed: 'This item was merged, so it cannot be re-admitted. Open a new ticket for further work.',
  readmission_land_pending: 'This item waits at land, or is fixing, with its pull request still open, so re-admitting would build a second one. Recheck, retry land or stop it instead.',
  land_account_unavailable: "This repository's factory account could not be used to merge for six hours: it is missing, switched off, or has no login. Fix it on the Repositories screen, then retry land or stop.",
  land_read_failed: 'The pull request or its ticket could not be read, and no merge was sent. After six hours of this the item waits for you: check that the repository, the pull request and the ticket still exist and that the factory account can read them, then retry land or stop.',
  land_merge_unconfirmed: 'A merge was sent, and GitHub has not confirmed whether it happened. The factory keeps reading and will record what GitHub did; check the pull request on GitHub.',
  land_policy_changed: 'The policy, permissions or applied labels changed. The factory did not merge the pull request. Retry land checks the current rules and requests a new decision when allowed. Stop land ends the wait and leaves the pull request open.',
  land_merge_unreadable: 'GitHub reports the pull request merged but did not say by whom or at which commit. The factory reads it again shortly.',
  merge_outcome_unknown: 'The merge was sent and its answer was lost. The factory reads the pull request to find out what happened, and never sends the merge blind.',
  readmission_merge_unconfirmed: 'A merge of this pull request may already have happened, and the factory is still reading GitHub to find out. Try again once it has recorded the outcome.',
  branch_delete_failed:'The pull request was merged, but its branch could not be deleted after three tries. Delete it on GitHub if it is still there.',
  ticket_close_unsupported: 'The ticket got a comment that the work is merged, but it was not closed: closing a Jira ticket needs a workflow transition the factory does not configure yet. Close it in Jira.',
  ticket_rule_changed: 'The ticket was not closed, because the repository\'s ticket rule changed to comment before the close was sent.',
  comment_not_sent: 'The ticket was not closed, because the comment that says why could not be sent. Close it by hand if the work is done.',
};

/**
 * Why land hands an item over, for copy only: `land.handedOver` says whether. A test reads WorkItemLifecycle, so this list cannot drift.
 */
export const LAND_HANDOFF_REASONS: readonly string[] = ['land_head_moved', 'land_checks_timeout', 'land_checks_not_code', 'land_blocked', 'land_pr_draft',
  'land_merge_refused', 'land_merge_method_not_allowed', 'land_fix_attempts_exhausted', 'land_item_limit_reached', 'land_fix_review_blocked',
  'land_fix_run_failed', 'land_fix_stopped', 'land_account_unavailable', 'land_read_failed', 'land_policy_changed'];

/** Every reason land puts on an item, an effect or a refusal. */
export const LAND_REASONS: readonly string[] = [...LAND_HANDOFF_REASONS, 'retry_land_required', 'retry_land_unavailable', 'retry_land_head_unavailable',
  'land_stopped_by_operator', 'landed', 'pr_closed_by_human', 'land_checks_failed', 'land_conflict',
  'land_branch_behind', 'readmission_landed', 'readmission_land_pending', 'branch_delete_failed', 'land_merge_unconfirmed', 'land_merge_unreadable',
  'merge_outcome_unknown', 'readmission_merge_unconfirmed', 'ticket_close_unsupported', 'ticket_rule_changed', 'comment_not_sent'];

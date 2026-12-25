import { AGENT_INTERNET_REASONS } from './agentInternetReasons';
import { VERIFY_ACCEPT_REASONS } from './verifyReasons';
import { DECISION_REASONS } from './decisionReasons';
import { budgetSentence, pricingSentence } from './moneyReasons';
import { REFUSAL_REASONS } from './refusalReasons';
import { REVIEW_FIX_REASONS } from './reviewFixReasons';

/**
 * One place for the words the factory puts on screen for a machine reason.
 *
 * The screens and the API client both need them: a reason is the coarse contract the backend keys
 * on, and the operator needs a sentence. Refusals that name a rule carry a detail as well — one
 * reason covers five plan rules, so "single_step_plan_required" alone cannot say what to change.
 */
const REASONS = new Map(Object.entries({ ...AGENT_INTERNET_REASONS, ...VERIFY_ACCEPT_REASONS, ...DECISION_REASONS, ...REFUSAL_REASONS, ...REVIEW_FIX_REASONS,
  ticket_body_empty: 'This ticket has no description, so there is nothing to build from. Write what the task must achieve, then prepare it again.',
  ticket_body_too_large: 'This ticket is too long to use as a specification. Shorten it, or link the detail from a shorter description.',
  build_defaults_missing: 'This repository has no build setup yet, so the factory does not know which branch, harness or model to use. Set it on the repository Factory tab, step 5.',
  preparation_failed: 'The factory could not prepare this task. The log names what failed; it will try again shortly.',
  already_prepared: 'This task is already prepared.',
  work_item_unknown: 'That work item no longer exists.',
  history_unreadable: 'The stored history of this item cannot be read, so only its ticket and its status are shown. The log of the orchestrator names the item.',
  specification_required: 'A specification is required before work can continue.',
  // Generated preparation (M4 slice 3): the factory writes these itself, so nobody is asked to prepare the task.
  specification_to_write: 'The factory will write the specification with the build model, from this ticket and the repository.',
  plan_to_write: 'The factory will write the plan with the build model, from the approved specification.',
  specification_written: 'The factory wrote the specification. Read it, then approve it or reject it.',
  spec_invalid: 'The specification the factory wrote twice still broke a rule: a heading was missing, the acceptance criteria had no list item, or it was over 16 KiB. Readmit to write it again, or stop.',
  draft_run_failed: 'The run that was writing the specification or plan failed. Look at its run, then readmit to write it again, or stop.',
  draft_binding_mismatch: 'A run result named another attempt of this item, so it was ignored.',
  plan_written: 'The factory wrote the plan. Read its steps, then approve, revise or reject it.',
  plan_invalid: 'The plan the factory wrote twice still broke a rule: a step was missing a field or over its length, two steps shared an id, there were more steps than the limit, it named another specification, or a step prompt would not fit. Readmit to write it again, or stop.',
  draft_setup_changed: 'The repository\'s build setup was saved while the specification and plan were being written, so they were made for other settings. Readmit to write them again under the current setup.',
  revision_limit_reached: 'All three revisions of this decision are used. Approve it or reject it.',
  revise_unavailable: 'Only a specification or plan the factory wrote can be revised, and only while its decision is open.',
  // Readmit reuses an approved specification and plan; Regenerate writes them again (M4 slice 3, A7).
  regenerated: 'Re-admitted to write the specification and plan again.',
  preparation_generated: 'The factory writes the specification and plan of this item, so its ticket cannot be copied as a task. Regenerate writes them again.',
  regenerate_unavailable: 'Only an item whose specification and plan the factory writes can regenerate them. This one copies its ticket as one step.',
  repository_account_missing: 'This repository has no factory or reviewer account bound, so its branches cannot be read. Bind an account on the Repositories screen.',
  branch_head_unsupported: 'This forge cannot report a branch head here. Type the full commit instead.',
  base_branch_blank: 'A base branch is required.',
  base_branch_invalid: 'That is not a valid branch name. A build would refuse it, so it cannot be saved.',
  model_name_invalid: 'That model name has characters a run cannot pass to the agent.',
  catalogue_unavailable: 'The model catalogue could not be read, so whether that model may run is unknown. The build was not started.',
  model_disabled: 'That model is switched off in the catalogue, so a run cannot call it.',
  subscription_not_allowed: 'This harness may not pay with a subscription. Pay with an API key.',
  harness_reviews_only: 'This harness only reviews pull requests; it cannot run builds. Choose another harness for builds.',
  subscription_not_signed_in: 'No subscription seat is signed in for this harness. Sign one in under Settings → AI providers → Harnesses, or pay with an API key.',
  subscription_unavailable: 'No signed-in subscription can be used: each is switched off, refused, resting, or needs to be signed in again. The build was not started.',
  subscription_resting: 'Every signed-in subscription rests after its usage limit. The run was not started. Look at Dashboard for the time.',
  key_address_changed: 'No API key of this provider can be used now: the address of the provider changed, and a key is not sent to a new address before you check it. Press Check on the key in Settings → AI providers.',
  subscription_unreadable: 'The stored subscription sign-in could not be read. Sign in again under Settings → AI providers → Harnesses.',
  // The deployment caps bind API-paid runs only; a seat is never refused by them (2026-12-02).
  deployment_spend_cap_reached: 'The deployment has spent its spend cap in the current window, so this run, paid with an API key, was not started. Capacity returns as older usage ages out, or raise the Spend cap in Settings → General.',
  deployment_call_cap_reached: 'The deployment has made its call cap of paid model calls in the current window, so this run, paid with an API key, was not started. Capacity returns as older calls age out, or raise the Call cap (calls per window) in Settings → General.',
  pay_with_invalid:'Choose how builds pay: an API key or a subscription.',
  model_not_run_by_harness: 'The agent image for that harness does not run this model. Choose one of the models it offers in the build setup.',
  effort_not_offered: 'That model does not offer this thinking level. Choose one of its own levels in the build setup.',
  effort_unverifiable: 'The models this harness runs are not known yet, so the thinking level cannot be checked. Use the model default, or wait for the list.',
  model_pricing_unavailable: 'That model has no price for input and output tokens, so a run with it would be refused.',
  harness_unconfigured: 'This deployment has no agent image for that harness. Choose one of the offered names.',
  toolchain_unconfigured: 'This deployment does not list the agent image this build needs. List the name again in the deployment, then re-admit the ticket if it stopped. Another agent image in the build setup does not change a ticket that is already prepared. To move a stopped ticket to it, re-admit first: with Regenerate if the factory wrote its plan, or else prepare it again while its approval before the build is open. With no such approval, the name must be listed again.',
  model_unknown: 'That model is not in the catalogue, or it is switched off. Choose an enabled model.',
  build_defaults_changed: 'Someone else saved the build setup while this form was open. Reload it and try again.',
  preparation_invalid: 'Choose how the specification and plan are made: copy the ticket as one step, or write them with the build model.',
  preparation_unavailable: 'This work item is already under way or finished, so it cannot be prepared now.',
  land_settings_changed: 'Someone else saved the land setup while this form was open. Reload it and try again.',
  merge_method_invalid: 'The merge method must be merge, squash or rebase.',
  ticket_rule_invalid: 'The ticket rule must be comment or close.',
  fix_attempts_invalid: 'Fix attempts must be a whole number from 0 to 10.',
  fix_settings_changed: 'Someone else saved the /fix setting while this form was open. Reload it and try again.',
  fix_settings_required: 'The request to save /fix was empty. Reload the page and try again.',
  fix_setting_invalid: 'Choose whether /fix is on or off.',
  repository_unknown: 'That repository is not registered.',
  human_takeover: 'A person acted on this item, so the factory stopped working on it.',
  operator_identity_required: 'Your sign-in did not carry a verified identity, so this change was not saved.',
  branch_head_unconfirmed: 'The forge did not confirm this branch. Check the branch name, and that the repository account can read it.',
  artifacts_registered: 'The prepared task references were registered.',
  specification_supplied: 'The registered specification was fetched and validated.',
  plan_supplied: 'The registered single-step plan was fetched and validated.',
  tracker_unavailable: 'The tracker did not answer. It is asked again.',
  tracker_rate_limited: 'The tracker takes no more requests from this account until its rate limit resets. The factory waits for that and then goes on.',
  tracker_rate_limit_persisted: 'The rate limit of the tracker did not end in six waits, so the factory stopped. Readmit the item when the account can send requests again.',
  label_audit_too_long: 'The history of this ticket is too long to read who applied its label. Use a new ticket for this work.',
  tracker_changed_during_read: 'The ticket changed while it was read. It is read again.',
  artifacts_changed: 'The tracker artifacts changed. Register their current versions before continuing.',
  artifacts_unavailable: 'The tracker artifacts could not be read. Check the references and source account.',
  single_step_plan_required: 'The plan must contain one step and reference this specification version.',
  publication_hold_unavailable: 'Build execution is waiting for publication hold support.',
  policy_changed_before_delivery: 'Policy changed before delivery completed. Delivery has stopped.',
  publication_permit_expired: 'No publication outcome was observed before permission expired. Delivery has stopped.',
  publication_dispatch_uncertain: 'Publication was not acknowledged. Its outcome is still being checked.',
  publication_dispatch_missed: 'Publication could not be dispatched. The current policy will be checked before retrying.',
  build_store_unavailable: 'The build store that has this build gives no answer. Delivery goes on when it answers.',
  publisher_not_ready: 'The run worker could not make the publisher of this build ready. Delivery is tried again each minute. The log of the run worker names the cause.',
  publication_failed: 'The publisher did not report a successful delivery.',
  held_run_not_ready: 'The build has no observed checkpoint ready for publication.',
  verified_build_required: 'Delivery requires verification of this build.',
  verified_checkpoint_not_observed: 'Verification of the retained build could not be confirmed.',
  draft_pr_unsupported: 'This forge cannot create the requested draft pull request.',
  requested_pr_state_not_observed: 'The forge did not confirm the requested pull request state.',
  proposal_outcome_unknown: 'The pull request response was lost. The forge is being checked for an existing request.',
  delivered_pr_required: 'Review is waiting for a delivered pull request.',
  review_result_pending: 'Waiting for a completed review of this build.',
  review_in_progress: 'The reviewer is reviewing this build now.',
  review_waits_on_conflict: 'The pull request conflicts with its base branch, so its checks cannot start and the review waits. Merge the base branch into the pull request branch and resolve the conflict.',
  review_refused: 'The reviewer refused this review, for example at a spend cap. Open it under Code reviews to see why.',
  review_cancelled: 'The review of this build was cancelled. Run it again from Code reviews.',
  review_superseded: 'A newer review replaced the one for this build.',
  review_observed: 'The reviewer only observed this pull request and did not review it. Switch reviews to active, then run it again.',
  review_failed: 'The review of this build failed. Open it under Code reviews to see why, fix the cause and run it again.',
  ready_for_review_pending: 'The draft pull request could not be marked ready for review yet. It is tried again.',
  ready_for_review_unsupported: 'This forge cannot mark a draft pull request ready for review, so the reviewer will not see it. Deliver as a regular pull request instead.',
  ready_for_review_not_observed: 'The forge did not confirm that the pull request is ready for review.',
  review_head_not_observed: 'The review and its posted result do not both cover this build.',
  review_pr_not_open: 'The reviewed pull request is closed or archived.',
  review_evidence_unreadable: 'The recorded review evidence could not be read. Review remains waiting.',
  review_blockers_open: 'The review still has unresolved blockers.',
  // No longer written (the round limit's hold went in v0.2.18, its one-release guard after it); history keeps it.
  review_round_limit: 'The review reached its round limit. A person decides: merge, or Re-run as full review.',
  policy_changed_before_dispatch: 'Policy changed before build dispatch. Re-admit under the current policy.',
  build_configuration_unavailable: 'Build settings, credentials or deployment limits prevented dispatch.',
  dispatch_uncertain: 'Build dispatch was not acknowledged. The run may have started; its result will resolve this state.',
  run_usage_unknown: 'Run usage could not be established. Further work is blocked until its spending can be accounted for.',
  actor_not_allowed: 'The person who applied this label is not on the source allowlist.',
  label_unattributed: 'The current label applier could not be confirmed.',
  actor_id_missing: 'The tracker did not identify the person who applied this label.',
  no_eligible_label: 'No current label is eligible to select a profile.',
  ceiling_missing: 'Configure a repository policy ceiling before admitting work.',
  policy_selected: 'The current labels selected this profile.',
  policy_clamped: 'The effective policy is restricted by another label, the admission version, or the ceiling.',
  intake_off: 'The effective policy does not allow intake.',
  spec_off: 'The effective policy stops before specification.',
  plan_off: 'The current policy stops before planning.',
  build_off: 'The current policy stops before building.',
  verify_off: 'The current policy stops before verification.',
  deliver_off: 'The current policy stops before delivery.',
  review_off: 'The current policy stops before review.',
  land_off: 'The current policy stops before merging.',
  spec_capability_unavailable: 'Specification generation is not available.',
  plan_capability_unavailable: 'Plan generation is not available.',
  build_capability_unavailable: 'Build execution is not available.',
  verify_capability_unavailable: 'Verification is not available for this item.',
  verify_failed: 'A check failed on this build. Retry the build with the failure, or stop.',
  verify_unverified: 'The checks did not run, so this build is not verified. It is not a pass. Accept it unverified, retry, or stop.',
  verify_stopped_by_operator: 'Stopped after verification, by an operator.',
  check_failed: 'A check command exited with an error.',
  no_checks_declared: 'No checks are set for this repository, so nothing was verified.',
  tool_missing: 'A tool was probably missing from the agent image (exit code 126 or 127).',
  timed_out: 'The checks did not finish within the verify time limit.',
  checkpoint_missing: "The build's commits could not be read for verification.",
  verify_could_not_run: 'Verification could not run.',
  runtime_quota_full: 'The checks could not start, because the quota of the run namespace was full. There is room again when a kept build is approved, when a stopped one is removed, or when the quota is raised.',
  // A plan built step by step (M4 slice 3, decisions 7 and 11).
  step_run_failed: "The step's run failed before it was verified; Retry builds this step again from where it started.",
  step_checkpoint_lost: "This step's commits are gone and so is where it started; Readmit builds the plan again from step 1.",
  plan_produced_no_change: 'Every step of the plan finished without changing anything, so there is nothing to deliver. Readmit to build it again, or stop.',
  verify_command_invalid: 'A check command is over 1000 characters, or there are more than 20.',
  verify_timeout_out_of_range: "The verify time limit is under 60 seconds or over this deployment's maximum.",
  deliver_capability_unavailable: 'Delivery is not available.',
  review_capability_unavailable: 'Review execution is not available.',
  land_capability_unavailable: 'Automatic merging is not available.',
  landed: 'The pull request was merged, and the item is complete.',
  pr_closed_by_human: 'Someone closed the pull request without merging it, so the item stopped.',
  land_head_moved: 'The pull request changed after its merge was approved. Retry land to decide on what is there now, or stop.',
  land_checks_timeout: 'The checks on the pull request did not finish in time. Look at them on GitHub, then retry land or stop.',
  land_checks_not_code: 'A check failed for a reason a code change cannot fix, such as a cancelled or stale run. Look at it on GitHub, then retry land or stop.',
  land_blocked: 'GitHub requires something only a person can give, such as an approving review or a resolved conversation. The Land step names what was found. Give it on GitHub, then retry land or stop.',
  land_pr_draft: 'The pull request is a draft, so GitHub will not merge it. Mark it ready for review, then retry land or stop.',
  land_merge_refused: 'GitHub refused the merge. Its message is shown with the item; fix the cause, then retry land or stop.',
  land_merge_method_not_allowed: 'This repository does not allow the saved merge method. Choose an allowed one in the land setup, then retry land or stop.',
  land_fix_attempts_exhausted: 'The checks still fail after every fix attempt the land setup allows. Look at them on GitHub, then retry land or stop.',
  land_item_limit_reached: 'A fix would go over a limit of this item. An admin can use Raise limits to go on. Otherwise stop.',
  land_fix_review_blocked: 'The reviewer found blockers in the fix. Read the review, then retry land or stop.',
  land_checks_failed: 'A check failed on the pull request, so the factory builds a fix on the same pull request. Land waits for your approval again after it.',
  land_conflict: 'The pull request conflicts with its base branch, so the factory merges the base in and resolves the conflicts on the same pull request. Land waits for your approval again after it.',
  land_branch_behind: 'The pull request is behind its base branch, so the factory merges the base in on the same pull request. This does not count as a fix attempt; land waits for your approval again after it.',
  land_fix_run_failed: 'The build that was fixing the pull request failed. Look at its run, then retry land or stop.',
  land_fix_stopped: 'The fix stopped before land could be approved again; the land step names why. Fix the cause, then retry land or stop.',
  retry_land_required: 'Land handed this item to you, so it goes on with Retry land, which records your note, or Stop. Recheck would open land again without either.',
  retry_land_unavailable: 'Retry land is for an item land handed to you, and Stop for an item waiting at land; this item is not waiting there. Read it again.',
  retry_land_head_unavailable: 'The pull request could not be read on GitHub, so it is unknown whether it still holds the approved head. Nothing changed; try again.',
  land_stopped_by_operator: 'Stopped at land by an operator. The pull request stays open; re-admitting builds the work again on a new pull request.',
  readmission_landed: 'This item was merged, so it cannot be re-admitted. Open a new ticket for further work.',
  readmission_land_pending: 'This item waits at land, or is fixing, with its pull request still open, so re-admitting would build a second one. Recheck, retry land or stop it instead.',
  land_account_unavailable: "This repository's factory account could not be used to merge for six hours: it is missing, switched off, or has no login. Fix it on the Repositories screen, then retry land or stop.",
  land_read_failed: 'The pull request or its ticket could not be read, and no merge was sent. After six hours of this the item waits for you: check that the repository, the pull request and the ticket still exist and that the factory account can read them, then retry land or stop.',
  land_merge_unconfirmed: 'A merge was sent, and GitHub has not confirmed whether it happened. The factory keeps reading and will record what GitHub did; check the pull request on GitHub.',
  land_policy_changed: 'The labels, the policy or the work source changed after land was approved, so nothing was merged. Retry land asks for a new approval under the current policy; or stop.',
  land_merge_unreadable: 'GitHub reports the pull request merged but did not say by whom or at which commit. The factory reads it again shortly.',
  merge_outcome_unknown: 'The merge was sent and its answer was lost. The factory reads the pull request to find out what happened, and never sends the merge blind.',
  readmission_merge_unconfirmed: 'A merge of this pull request may already have happened, and the factory is still reading GitHub to find out. Try again once it has recorded the outcome.',
  branch_delete_failed:'The pull request was merged, but its branch could not be deleted after three tries. Delete it on GitHub if it is still there.',
  ticket_close_unsupported: 'The ticket got a comment that the work is merged, but it was not closed: closing a Jira ticket needs a workflow transition the factory does not configure yet. Close it in Jira.',
  ticket_rule_changed: 'The ticket was not closed, because the repository\'s ticket rule changed to comment before the close was sent.',
  comment_not_sent: 'The ticket was not closed, because the comment that says why could not be sent. Close it by hand if the work is done.',
  source_unavailable: 'The work source or its serving account is unavailable.',
  phase_started: 'This phase has started.',
  phase_completed: 'This phase completed.',
  phase_failed: 'This phase failed.',
  all_phases_completed: 'All workflow phases completed.',
  policy_cap_reached: 'This item reached a limit of its policy. An admin can use Raise limits to go on.',
  limit_raise_unavailable: 'This item is not stopped at a limit now, so there is nothing to raise. Read it again.',
  limit_still_reached: 'The new numbers do not free this item, so nothing was recorded.',
  limits_changed: 'The numbers changed after they were shown, so nothing was recorded. Check them again.',
  limit_build_ended: 'The finished build of this item is no longer kept, so raising its limits cannot continue it. Readmit builds the work again.',
  work_item_changed: 'The item changed in the meantime. Read it again.',
  review_fix_not_auto: 'The current policy does not let the factory repair a review by itself.',
  approval_required: 'An operator decision is required before this phase can start.',
  gate_rejected: 'An operator rejected this phase.',
  intake_approval_unavailable: 'Intake needs approval, but this approval capability is not available yet.',
  spec_approval_unavailable: 'Specification needs approval, but this approval capability is not available yet.',
}));

export function workReason(reason: string) {
  const [head, payload] = reason.split(/:(.*)/s);
  if (head === 'key_budget_reached') return budgetSentence(payload ?? '');
  if (head === 'model_pricing_incomplete') return pricingSentence(payload ?? '');
  return REASONS.get(reason) ?? reason;
}

/** The rule that refused a registration. The backend sends these beside the coarse reason. */
const DETAILS = new Map(Object.entries({
  plan_not_json: 'The plan ticket body is not valid JSON. Copy the format again, and keep the instruction on a single line.',
  plan_schema_version: 'The plan must be a JSON object with "schemaVersion": 1.',
  plan_specification_mismatch: 'The plan names a different specification version. Read the specification version again, then copy its digest into the plan.',
  plan_step_count: 'The plan must contain exactly one step.',
  plan_step_fields: 'The plan step needs an id and an instruction, and neither may be blank.',
  specification_changed: 'The specification ticket changed after it was checked. Check the references again.',
  plan_changed: 'The plan ticket changed after it was checked. Check the references again.',
}));

/** What to tell the operator about a refusal: the rule when the backend named one, else the reason. */
export function workRefusal(reason: string, detail: string | null): string {
  return (detail ? DETAILS.get(detail) : undefined) ?? workReason(reason);
}

/** Why an open protected-path decision refuses Retry or Deliver. Raise limits is not offered there, also not after Stop, so it is not named. */
export function protectedPathRefusal(reason: string, detail: string | null): string {
  return reason === 'policy_cap_reached' ? 'A limit of this item is used up.' : workRefusal(reason, detail);
}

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

/** A land reason, with GitHub's own words beside it when GitHub gave any: the operator acts on what GitHub said. */
export function landReason(reason: string, message: string | null): string {
  const sentence = workReason(reason);
  return message ? `${sentence} GitHub said: “${message}”` : sentence;
}

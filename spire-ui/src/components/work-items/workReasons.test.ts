import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { LAND_HANDOFF_REASONS, LAND_REASONS } from './landReasons';
import { landReason, workReason, workRefusal } from './workReasons';
import { REVIEW_FIX_HANDOFF_REASONS } from './reviewFixReasons';

/**
 * A stopped item has to say what to change. The pricing refusal carries its own payload — the token
 * types nobody priced — because "pricing" alone sent operators back to Settings to re-enter rates they
 * had already entered (M3.5 part D).
 */
describe('workReason', () => {
  it('names the token types a stopped build could not price', () => {
    const sentence = workReason('model_pricing_incomplete:CACHED_INPUT,REASONING');
    expect(sentence).toContain('Cached input, Reasoning');
    expect(sentence).toContain('Settings → AI providers → Models');
  });

  it('still answers for a reason that carries no payload', () => {
    expect(workReason('run_usage_unknown')).toContain('Run usage could not be established');
  });

  it('says something usable when the payload is empty', () => {
    expect(workReason('model_pricing_incomplete:')).toContain('cannot price what this harness reports');
  });

  it('says that a rate limit ends by itself', () => {
    expect(workReason('tracker_rate_limited')).toContain('until its rate limit resets');
    expect(workReason('tracker_unavailable')).toContain('asked again');
  });

  it('says what to do when waiting did not help', () => {
    expect(workReason('tracker_rate_limit_persisted')).toContain('Readmit the item');
    expect(workReason('label_audit_too_long')).toContain('Use a new ticket');
  });

  it('passes an unknown reason through rather than inventing one', () => {
    expect(workReason('TEST-reason-nobody-wrote')).toBe('TEST-reason-nobody-wrote');
  });

  it('names resting seats and where to read the time', () => {
    expect(workReason('subscription_resting')).toContain('Look at Dashboard for the time.');
  });

  it('says what to press when a key waits at a new address', () => {
    expect(workReason('key_address_changed')).toContain('Press Check on the key in Settings → AI providers.');
  });

  it('names a spent key budget, the day it starts again and where to raise it', () => {
    expect(workReason('key_budget_reached')).toContain('can be used now, and at least one has reached its budget.');
    expect(workReason('key_budget_reached:2027-01-01')).toContain('The first budget starts again on 2027-01-01 (UTC).');
    expect(workReason('key_budget_reached:2027-01-01')).toContain('Raise a budget in Settings → AI providers');
    expect(workReason('key_budget_reached')).not.toContain('starts again');
  });

  it('names the cap that fired and the field that raises it (2026-12-02)', () => {
    expect(workReason('deployment_call_cap_reached')).toContain('Call cap (calls per window) in Settings → General');
    expect(workReason('deployment_spend_cap_reached')).toContain('Spend cap in Settings → General');
    expect(workReason('deployment_spend_cap_reached')).not.toContain('Call cap');
  });

  it('prefers the rule a refusal names over its coarse reason', () => {
    expect(workRefusal('single_step_plan_required', 'plan_step_count')).toContain('exactly one step');
    expect(workRefusal('single_step_plan_required', null)).toContain('one step and reference');
  });
});

describe('ticket after land (M4)', () => {
  it.each(['ticket_close_unsupported', 'ticket_rule_changed', 'comment_not_sent'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

describe('verify reasons (M4)', () => {
  it.each(['verify_failed', 'verify_unverified', 'verify_accepted_unverified', 'verify_skipped_no_checks', 'accept_requires_unverified_result',
    'unverified_result_not_acceptable', 'verify_stopped_by_operator', 'check_failed', 'no_checks_declared', 'tool_missing',
    'timed_out', 'checkpoint_missing', 'verify_could_not_run', 'runtime_quota_full', 'verify_command_invalid', 'verify_timeout_out_of_range'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

it('names a full quota without telling a reader of the history to press a button', () => {
  expect(workReason('runtime_quota_full')).toContain('quota');
  expect(workReason('runtime_quota_full')).not.toContain('Retry build');
});

describe('land setup reasons (M4 land)', () => {
  it.each(['land_settings_changed', 'merge_method_invalid', 'ticket_rule_invalid', 'fix_attempts_invalid'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

it.each(['fix_settings_changed', 'fix_settings_required', 'fix_setting_invalid', 'human_takeover'])('%s has a sentence', reason => {
  expect(workReason(reason)).not.toBe(reason);
});

it('offers a reload after a stale /fix save', () => {
  expect(workReason('fix_settings_changed')).toContain('Reload it');
});

describe('land reasons (M4)', () => {
  it('explains a policy hand-off before or after approval', () => {
    const reason = workReason('land_policy_changed');
    expect(reason).toContain('Retry land');
    expect(reason).toContain('Stop land');
    expect(reason).not.toMatch(/approved|after approval/i);
    expect(workReason('retry_land_unavailable')).toContain('policy');
    expect(workReason('land_head_moved')).toContain('reviewed commit');
  });
  it.each(['landed', 'pr_closed_by_human', 'land_head_moved', 'land_checks_timeout', 'land_checks_not_code', 'land_blocked', 'land_pr_draft',
    'land_merge_refused', 'land_merge_method_not_allowed', 'land_fix_attempts_exhausted', 'land_item_limit_reached', 'land_fix_review_blocked',
    'land_checks_failed', 'land_conflict', 'land_branch_behind', 'land_fix_run_failed', 'land_fix_stopped', 'readmission_landed', 'readmission_land_pending',
    'branch_delete_failed', 'land_account_unavailable', 'land_read_failed', 'land_merge_unconfirmed', 'land_merge_unreadable',
    'merge_outcome_unknown', 'readmission_merge_unconfirmed'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

// M4 land slice 8: every reason land can show reads as a sentence, and a hand-off names what GitHub said.
describe('every land reason (M4 land)', () => {
  it('covers Retry land, Stop and every hand-off', () => {
    expect(LAND_REASONS).toEqual(expect.arrayContaining(['retry_land_required', 'retry_land_unavailable', 'retry_land_head_unavailable',
      'land_stopped_by_operator', ...LAND_HANDOFF_REASONS]));
  });
  it.each([...LAND_REASONS])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
  // The screen's list is copy only; the server says which reasons hand an item over. Read the contract's set so a reason
  // added there without a sentence here fails (review of the branch).
  it('has a sentence for every hand-off reason the contract names', () => {
    const java = readFileSync(join(process.cwd(), '..', 'spire-contract', 'src', 'main', 'java', 'dev', 'codespire', 'contract', 'work', 'WorkItemLifecycle.java'), 'utf8');
    const declaration = /LAND_HANDOFF_REASONS\s*=\s*java\.util\.Set\.of\(([^)]*)\)/.exec(java);
    expect(declaration, 'WorkItemLifecycle.LAND_HANDOFF_REASONS is declared').not.toBeNull();
    const contract = [...(declaration?.[1] ?? '').matchAll(/"([a-z_]+)"/g)].map(match => match[1]);
    expect(contract.length).toBeGreaterThan(0);
    expect([...LAND_HANDOFF_REASONS].sort()).toEqual([...contract].sort());
    for (const reason of contract) expect(workReason(reason), reason).not.toBe(reason);
  });
  it('has a sentence for every review fix hand-off the contract names (artyomsv/code-spire#623)', () => {
    const java = readFileSync(join(process.cwd(), '..', 'spire-contract', 'src', 'main', 'java', 'dev', 'codespire', 'contract', 'work', 'WorkReviewFixLifecycle.java'), 'utf8');
    const declaration = /REVIEW_FIX_HANDOFF_REASONS\s*=\s*Set\.of\(([^)]*)\)/.exec(java);
    expect(declaration, 'WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS is declared').not.toBeNull();
    const contract = [...(declaration?.[1] ?? '').matchAll(/"([a-z_]+)"/g)].map(match => match[1]);
    expect(contract.length).toBeGreaterThan(0);
    expect(workReason('review_fix_checks_insufficient')).toContain('could not read');
    expect(workReason('review_fix_checks_external')).toContain('Only CI infrastructure failures remain');
    expect(workReason('review_fix_checks_unlocated')).toContain('Access is not the problem');
    expect(workReason('review_fix_checks_rerun_refused')).toContain('Actions: Read and write');
    expect(workReason('review_fix_checks_not_restarted')).toContain('Automatic restart');
    expect(workReason('review_checks_run_again')).toContain('at most one automatic rerun per pull request head');
    expect(workReason('review_fix_checks_rerun_refused')).not.toContain('no failed check');
    expect(workReason('review_fix_checks_left')).toContain('Nothing was pushed');
    expect(workReason('review_fix_checks_unreported')).toContain('Nothing was pushed');
    expect([...REVIEW_FIX_HANDOFF_REASONS].sort()).toEqual([...contract].sort());
    for (const reason of [...contract, 'review_fix_requested', 'review_fix_waits_for_manual_fix', 'review_fix_stopped_by_operator', 'readmission_review_fix_pending']) expect(workReason(reason), reason).not.toBe(reason);
  });
  it('quotes what GitHub said beside a hand-off', () => {
    const sentence = landReason('land_blocked', 'TEST-At least 1 approving review is required');
    expect(sentence).toContain('GitHub requires something only a person can give');
    expect(sentence).toContain('TEST-At least 1 approving review is required');
    expect(landReason('land_blocked', null)).toBe(workReason('land_blocked'));
  });
});

describe('preparation setting reasons (M4 slice 3)', () => {
  it.each(['preparation_invalid'])('every new reason has a sentence: %s', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });

  // The item's refusal talks about the item, not about the build setup.
  it('keeps the item refusal about the item', () => {
    expect(workReason('preparation_unavailable')).toContain('under way or finished');
    expect(workReason('preparation_unavailable')).not.toContain('specifications and plans');
  });
});

describe('readmit and regenerate reasons (M4 slice 3, A7)', () => {
  it.each(['regenerated', 'regenerate_unavailable', 'preparation_generated'])('every new reason has a sentence: %s', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

describe('draft reasons (M4 slice 3)', () => {
  it.each(['specification_to_write', 'plan_to_write'])('every new reason has a sentence: %s', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });

  // The factory writes these itself; the sentence must not send the reader to prepare the task by hand.
  it('says the factory writes the draft', () => {
    expect(workReason('specification_to_write')).toContain('factory');
    expect(workReason('plan_to_write')).toContain('factory');
  });
});

describe('specification run reasons (M4 slice 3)', () => {
  it.each(['spec_invalid', 'draft_run_failed', 'specification_written', 'draft_binding_mismatch'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

describe('plan run and revision reasons (M4 slice 3)', () => {
  it.each(['plan_invalid', 'plan_written', 'draft_setup_changed', 'revision_limit_reached', 'revise_unavailable'])(
    '%s has a sentence', reason => {
      expect(workReason(reason)).not.toBe(reason);
    });
});

describe('plan step reasons (M4 slice 3)', () => {
  it.each(['step_run_failed', 'step_checkpoint_lost', 'plan_produced_no_change'])('%s has a sentence', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
  it('no longer says a plan of steps cannot be built', () => {
    expect(workReason('plan_steps_unavailable')).toBe('plan_steps_unavailable');
  });
});

describe('harness refusal reasons (harness reviews 3b)', () => {
  it('labels subscription_not_allowed and harness_reviews_only', () => {
    expect(workReason('subscription_not_allowed')).not.toBe('subscription_not_allowed');
    expect(workReason('harness_reviews_only')).not.toBe('harness_reviews_only');
  });
  it('says that a stopped ticket whose agent image is no longer listed is re-admitted before anything else', () => {
    const text = workReason('toolchain_unconfigured');
    expect(text).toContain('List the name again in the deployment, then re-admit');
    // The server refuses to prepare a ticket again in a generation that has a build attempt.
    expect(text.indexOf('re-admit first')).toBeGreaterThan(-1);
    expect(text.indexOf('re-admit first')).toBeLessThan(text.indexOf('prepare it again'));
    expect(text).toContain('With no such approval, the name must be listed again');
  });
  it('no longer names Codex when no seat is signed in', () => {
    expect(workReason('subscription_not_signed_in')).toContain('No subscription seat');
  });
});

// Resume is offered only in some states (WorkItemActions), so the sentence must not send a reader to a button that is not there.
it('human_takeover names no action', () => {
  expect(workReason('human_takeover')).not.toMatch(/resume/i);
});

describe('raise limits (artyomsv/code-spire#755)', () => {
  it.each(['policy_cap_reached', 'review_fix_item_limit_reached', 'review_fix_conflict_limit_reached', 'land_item_limit_reached'])(
    'names Raise limits for every limit reason: %s', reason => {
      expect(workReason(reason)).toContain('Raise limits');
      expect(workReason(reason)).not.toMatch(/recheck|after raising/i);
    });

  it.each(['work_item_changed', 'limit_raise_unavailable', 'limit_still_reached', 'limits_changed', 'limit_build_ended', 'no_eligible_label', 'ceiling_missing',
    'review_fix_not_auto', 'review_fix_already_made', 'deliver_off', 'land_head_moved', 'retry_land_unavailable', 'retry_land_head_unavailable',
    'authority_changed_during_read', 'artifacts_changed_during_read'])('has a text for every refusal of the raise: %s', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });
});

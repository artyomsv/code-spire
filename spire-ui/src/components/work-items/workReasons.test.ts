import { describe, expect, it } from 'vitest';
import { workReason, workRefusal } from './workReasons';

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

  it('names the check and the tool of a refused build setup', () => {
    expect(workReason('verify_tools:2:tool_unknown:test-gone')).toContain('Check 2 of the build setup uses the tool test-gone');
    expect(workReason('verify_tools:1:TEST-new-rule')).toBe('Check 1 of the build setup has tools that are refused (TEST-new-rule). Change its tools.');
  });

  it.each(['check_image_unavailable', 'image_registry_required', 'verify_tools_mismatch', 'verify_tools_invalid', 'verify_tools_required'])(
    'has a sentence for %s', reason => {
      expect(workReason(reason)).not.toBe(reason);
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

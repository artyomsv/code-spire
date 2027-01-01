import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { LAND_HANDOFF_REASONS, LAND_REASONS } from './landReasons';
import { landReason, workReason } from './workReasons';
import { REVIEW_FIX_HANDOFF_REASONS } from './reviewFixReasons';

describe('land reasons (M4)', () => {
  it('explains a policy hand-off before or after approval', () => {
    const reason = workReason('land_policy_changed');
    expect(reason).toContain('Retry land');
    expect(reason).toContain('Stop land');
    expect(reason).not.toMatch(/approved|after approval/i);
    expect(workReason('retry_land_unavailable')).toContain('policy');
    expect(workReason('land_head_moved')).toContain('reviewed commit');
    expect(workReason('land_head_moved')).toContain('prepared base branch');
    expect(workReason('land_item_limit_reached')).toContain('Land is waiting at an item limit');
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
    expect(workReason('review_fix_checks_unlocated')).toContain('available logs and annotations');
    expect(workReason('review_fix_checks_unlocated')).not.toMatch(/from the start|beginning/i);
    expect(workReason('review_fix_checks_rerun_refused')).toContain('Actions: Read and write');
    expect(workReason('review_fix_checks_not_restarted')).toContain('Automatic restart');
    expect(workReason('review_checks_run_again')).toContain('at most one automatic rerun per pull request head');
    expect(workReason('review_fix_checks_rerun_refused')).not.toContain('no failed check');
    const checksLeft = workReason('review_fix_checks_left');
    expect(checksLeft).toContain('Nothing was pushed');
    expect(checksLeft).toContain('If the scan stopped at the size or time limit, open the job');
    for (const reason of [checksLeft, workReason('review_fix_checks_unlocated')]) {
      expect(reason).toMatch(/size or time limit/i);
      expect(reason).not.toMatch(/tail|from the end|raise the limit/i);
    }
    expect(checksLeft).toContain('With automatic review');
    expect(checksLeft).toContain('pull request is still open on this commit and item limits allow it');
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

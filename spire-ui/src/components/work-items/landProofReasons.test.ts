import { describe, expect, it } from 'vitest';
import { workReason } from './workReasons';

describe('a review that waits, and a land without a proof (artyomsv/code-spire#774)', () => {
  it.each(['reviewer_not_collaborator', 'reviewer_not_added', 'reviewer_request_unprocessable', 'reviewer_login_unknown'])(
    'says that the reviewer is asked again: %s', reason => {
      expect(workReason(reason)).toContain('asks again after 10 minutes');
      expect(workReason(reason)).toContain('The request does not start the review');
    });

  it.each(['request_reviewers_unsupported', 'factory_account_unavailable'])('has a text for %s', reason => {
    expect(workReason(reason)).not.toBe(reason);
  });

  it('says which checks prove a commit that the factory did not verify', () => {
    expect(workReason('land_checks_required')).toContain('at least one check must succeed');
    expect(workReason('land_checks_required')).toContain('Skipped and neutral checks do not count');
    expect(workReason('land_checks_timeout')).toContain('none succeeded');
  });
});

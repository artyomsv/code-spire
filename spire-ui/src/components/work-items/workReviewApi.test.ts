import { expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import type { WorkExecution } from './workPreparationApi';
import { recordedReviewPage, workItemReview } from './workReviewApi';

// Without the check the refusal's body would read as an answer without a review: "not seen yet".
it('rejects a refusal, whatever its body holds', async () => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValue(Response.json({ reason: 'TEST-refused' }, { status: 403 }));
  await expect(workItemReview('TEST-item')).rejects.toThrow();
});

it('asks for the review of the item by its encoded id', async () => {
  const fetch = vi.spyOn(auth, 'apiFetch').mockResolvedValue(Response.json({ review: null }));
  await expect(workItemReview('TEST-item/1')).resolves.toEqual({ review: null });
  expect(fetch.mock.calls[0][0]).toBe('/api/work-items/TEST-item%2F1/review');
});

const recorded = (reviewId: string | null, generation = 1) => {
  const execution: WorkExecution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation, buildAttemptId: 'TEST-attempt', preparationBinding: 'a'.repeat(64) },
    head: 'b'.repeat(40), verificationAttempt: null, pullRequest: { number: 901, url: 'https://forge.example.test/TEST-pull/901', draft: false }, reviewId };
  return recordedReviewPage({ generation: 1, progress: { execution }, pullRequest: execution.pullRequest });
};

it('knows the page of the review the current build recorded, and of no other', () => {
  expect(recorded('review::TEST-group/TEST-sub/TEST-repo#901')).toBe('/r/TEST-group%2FTEST-sub/TEST-repo/901');
  expect(recorded('review::TEST-owner/TEST-repo#902')).toBeNull();
  expect(recorded('TEST-review')).toBeNull();
  expect(recorded(null)).toBeNull();
  expect(recorded('review::TEST-owner/TEST-repo#901', 2)).toBeNull();
});

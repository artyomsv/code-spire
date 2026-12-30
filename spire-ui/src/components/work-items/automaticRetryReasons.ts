const STATUS = 'a commit status failed after review';
const CONFLICT = 'the pull request conflicts with its base branch';

/** What changed before the one automatic repair, as the end of a sentence. Only a repair is remembered as used. */
export const REPAIR_CHANGES = new Map([['retry_new_conflict', CONFLICT], ['retry_land_conflict', CONFLICT], ['retry_land_status', STATUS]]);

/** What the factory did by itself after a hand-off, for the history (artyomsv/code-spire#754). */
export const AUTOMATIC_RETRY_REASONS: Record<string, string> = {
  retry_land_status: 'The factory withdrew the land approval request because a commit status failed after review',
  retry_new_conflict: `The factory tried again by itself: ${CONFLICT}`,
  retry_land_conflict: `The factory tried again by itself: ${CONFLICT}`,
  retry_review_passed: 'The factory went on by itself: the review of this commit passed',
  retry_land_cause_gone: 'The factory went on by itself: nothing blocks the merge any more',
};

/** What each value of `waitsFor` waits for, and what starts then. */
export const WAITS_FOR = new Map([
  ['status', 'If a counted commit status fails with a description, the factory withdraws this approval request and starts one repair.'],
  ['conflict', 'The pull request conflicts with its base branch: the factory starts one repair.'],
  ['base_files', 'The base branch changes a file of this pull request and still conflicts: the factory starts one repair.'],
  ['review', 'The review of this commit passes: the factory asks for the land approval.'],
  ['land', 'The checks pass and nothing blocks the merge: the factory asks for a new land approval.'],
]);

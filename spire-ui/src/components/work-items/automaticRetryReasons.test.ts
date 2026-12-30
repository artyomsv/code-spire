import { describe, expect, it } from 'vitest';
import { roundReason, workReason } from './workReasons';

describe('automatic try (artyomsv/code-spire#754)', () => {
  it.each([['retry_new_conflict', 'tried again'], ['retry_land_conflict', 'tried again'], ['retry_review_passed', 'went on'],
    ['retry_land_cause_gone', 'went on']])('%s says that the factory %s by itself', (reason, words) => {
    expect(workReason(reason)).toContain(`The factory ${words} by itself: `);
  });

  it('explains why the land approval disappeared', () => {
    expect(workReason('retry_land_status')).toContain('withdrew the land approval request');
  });

  it.each([['publication_failed', 'The push did not succeed. '], ['gate_rejected', 'The verify gate was rejected. '],
    ['gate_expired', 'Nobody answered the verify gate in time. '], [null, 'The run was cancelled. ']])('names why a round stopped: %s', (note, cause) => {
    expect(roundReason('review_fix_stopped', note)).toBe(cause + workReason('review_fix_stopped'));
  });

  it('keeps the text of a stop with an unknown note, and of a round that did not stop', () => {
    expect(roundReason('review_fix_stopped', 'TEST-note')).toBe(`${workReason('review_fix_stopped')} (TEST-note)`);
    expect(roundReason('review_fix_run_failed', null)).toBe(workReason('review_fix_run_failed'));
  });

  it('tells a repair that was made from a merge that was tried', () => {
    expect(workReason('review_fix_already_made')).toContain('See the round under Review');
    expect(workReason('review_fix_conflict_already_tried')).toContain('tried to merge the base branch into this commit');
  });
});

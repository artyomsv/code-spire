import { describe, expect, it } from 'vitest';
import { restartSentence, type ReviewRestart } from './reviewRestart';

const restart = (over: Partial<ReviewRestart>): ReviewRestart => ({
  state: 'scheduled', number: 1, maximum: 3, dueAt: '1970-01-02T01:15:00', endReason: null, ...over,
});

describe('restartSentence', () => {
  it('says when a scheduled restart is due, with the date only on another day', () => {
    const time = new Date('1970-01-02T01:15:00').toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    const day = new Date('1970-01-02T01:15:00').toLocaleDateString();
    expect(restartSentence(restart({}), new Date('1970-01-02T00:30:00'))).toBe(`Restarts at ${time} (1 of 3).`);
    expect(restartSentence(restart({}), new Date('1970-01-01T23:30:00'))).toBe(`Restarts at ${day} ${time} (1 of 3).`);
  });

  it('says that a claimed restart starts now', () => {
    expect(restartSentence(restart({ state: 'starting', number: 2 }))).toBe('Restarting now (2 of 3).');
  });

  it('counts the restarts that were made, not the one that was not', () => {
    expect(restartSentence(restart({ state: 'ended', number: 4, endReason: 'maximum' })))
      .toBe('It failed after 3 automatic restarts. Re-run it when the cause is repaired.');
    expect(restartSentence(restart({ state: 'ended', number: 2, maximum: 1, endReason: 'maximum' })))
      .toContain('after 1 automatic restart.');
  });

  it('names a passed window and a cancel, and says nothing for the rest', () => {
    expect(restartSentence(restart({ state: 'ended', endReason: 'window' }))).toContain('has passed');
    expect(restartSentence(restart({ state: 'ended', endReason: 'cancelled' }))).toContain('cancelled');
    expect(restartSentence(restart({ state: 'ended', endReason: 'switched_off' }))).toBeNull();
    expect(restartSentence(restart({ state: 'ended', endReason: 'moved_on' }))).toBeNull();
    expect(restartSentence(null)).toBeNull();
  });
});

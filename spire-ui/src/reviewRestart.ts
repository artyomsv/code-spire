/** The automatic restart of a failed review's current round; `number - 1` restarts were made before it. */
export interface ReviewRestart {
  state: 'scheduled' | 'starting' | 'ended';
  number: number;
  maximum: number;
  dueAt: string;
  endReason: 'maximum' | 'window' | 'switched_off' | 'cancelled' | 'moved_on' | null;
}

/** "01:15" today, else with its date, in the viewer's time zone. */
function dueText(dueAt: string, now: Date): string {
  const due = new Date(dueAt);
  const time = due.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  return due.toDateString() === now.toDateString() ? time : `${due.toLocaleDateString()} ${time}`;
}

function made(restart: ReviewRestart): string {
  const count = restart.number - 1;
  return `${count} automatic restart${count === 1 ? '' : 's'}`;
}

/**
 * What a failed review's page says about its automatic restart, or null when there is nothing to say: the operator
 * switched restarts off, or the review moved on, and the failure's own note is the whole story.
 */
export function restartSentence(restart: ReviewRestart | null | undefined, now: Date = new Date()): string | null {
  if (!restart) return null;
  if (restart.state === 'starting') return `Restarting now (${restart.number} of ${restart.maximum}).`;
  if (restart.state === 'scheduled') {
    return `Restarts at ${dueText(restart.dueAt, now)} (${restart.number} of ${restart.maximum}).`;
  }
  switch (restart.endReason) {
    case 'maximum':
      return `It failed after ${made(restart)}. Re-run it when the cause is repaired.`;
    case 'window':
      return 'The time for automatic restarts has passed. Re-run it when the cause is repaired.';
    case 'cancelled':
      return 'The automatic restart was cancelled.';
    default:
      return null;
  }
}

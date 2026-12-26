import { formatEventTime } from '../../format';
import { REPAIR_CHANGES, WAITS_FOR } from './automaticRetryReasons';
import type { AutomaticRetryView } from './workItemDetailTypes';

/** What the factory does by itself with an item that it handed over (artyomsv/code-spire#754). The server decides; null says nothing. */
export default function AutomaticRetry({ retry }: { retry: AutomaticRetryView | null | undefined }) {
  if (!retry) return null;
  // A newer server can wait for something this screen has no words for.
  const waits = retry.waitsFor.flatMap(name => WAITS_FOR.get(name) ?? []);
  const text = sentence(retry, waits.length > 0);
  if (!text) return null;
  return <div className="factory-note" role="group" aria-label="Automatic try">{text}
    {retry.busy && waits.length > 0 && ' Something is still at work on this pull request, and the factory waits for its end first.'}
    {waits.length > 0 && <ul>{waits.map(wait => <li key={wait}>{wait}</li>)}</ul>}
  </div>;
}

function sentence(retry: AutomaticRetryView, isWaiting: boolean): string | null {
  switch (retry.state) {
    case 'waiting': return isWaiting
      ? 'The factory goes on by itself when one of these happens. It looks at a batch of items every 2 minutes, so with many items it can take longer. Until then nothing runs.' : null;
    case 'used': return usedSentence(retry);
    case 'limit': return 'A limit of this item is used up, so the factory cannot go on by itself.';
    case 'person': return 'The factory does not try again by itself. A person must decide.';
    default: return null;
  }
}

function usedSentence({ at, change }: AutomaticRetryView): string {
  const cause = change ? REPAIR_CHANGES.get(change) : undefined;
  return `The factory already started one more repair on this commit by itself${at ? `, on ${formatEventTime(at)}` : ''}${cause ? `, because ${cause}` : ''}.`
    + ' It starts no other one on this commit.';
}

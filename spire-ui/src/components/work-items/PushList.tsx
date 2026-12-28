import { useState } from 'react';
import { formatEventTime } from '../../format';
import type { StepItem } from './StepEvidence';
import { checksWords, standingOf } from './pullRequestWords';
import { pushesOf, type Push } from './pushes';
import { useReviewFixes } from './useReviewFixes';

const SHOWN = 3;

const short = (sha: string) => sha.slice(0, 7);

function PushRow({ push, live }: { push: Push; live: string | null }) {
  return <tr>
    <td>{push.what}</td>
    <td><code title={push.head}>{short(push.head)}</code></td>
    <td className="nowrap">{formatEventTime(push.at)}</td>
    <td>{push.result ?? live ?? '—'}</td>
  </tr>;
}

function Rows({ pushes, item }: { pushes: Push[]; item: StepItem }) {
  const [isWhole, setWhole] = useState(false);
  const newestFirst = [...pushes].reverse();
  const hidden = isWhole ? 0 : Math.max(0, pushes.length - SHOWN);
  const read = standingOf(item)?.isOpen ? item.pullRequestState : null;
  const live = read?.checks && newestFirst[0].head === read.headSha ? checksWords(read.checks) : null;
  return <>
    <div className="prov-scroll"><table className="prov-table" aria-label="Pushes">
      <thead><tr><th>Push</th><th>Commit</th><th>Pushed</th><th>Result</th></tr></thead>
      <tbody>{newestFirst.slice(0, newestFirst.length - hidden).map((push, index) =>
        <PushRow key={push.head} push={push} live={index === 0 ? live : null} />)}</tbody>
    </table></div>
    {hidden > 0 && <button type="button" className="btn-ghost sm" onClick={() => setWhole(true)}>Show {hidden} earlier {hidden === 1 ? 'push' : 'pushes'}</button>}
    {read && !pushes.some(push => push.head === read.headSha) && <p className="factory-note">
      The pull request was at <code>{short(read.headSha)}</code> when Spire read it. A person pushed that commit, or Spire did not record its own push yet.</p>}
  </>;
}

/** What the factory pushed to the pull request in this attempt, the newest first, and how each push ended. */
export default function PushList({ item }: { item: StepItem }) {
  const { data, error } = useReviewFixes(item);
  if (!item.pushes) return null;
  const pushes = pushesOf(item.pushes, data?.rounds ?? []);
  return <>
    <h4 className="sub-head">Pushes</h4>
    {error && <p className="prov-error" role="alert">The repair rounds could not be read{data && ' again'}, so a push can be without its round or its result: {error.message}</p>}
    {pushes.length > 0 ? <Rows pushes={pushes} item={item} /> : <p className="factory-note">No push of this attempt is recorded.</p>}
  </>;
}

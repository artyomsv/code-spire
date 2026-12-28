import { useState } from 'react';
import { formatEventTime } from '../../format';
import type { StepItem } from './StepEvidence';
import { checksWords, standingOf } from './pullRequestWords';
import { pushesOf, type Push, type PushResult } from './pushes';
import { usePlanRows } from './usePlanRows';
import { useReviewFixes } from './useReviewFixes';

const SHOWN = 3;
const RESULT_WORDS: Record<PushResult, string> = { ci_failed: 'CI failed', reviewed: 'Reviewed', conflicted: 'Conflicted with its base' };

const short = (sha: string) => sha.slice(0, 7);

function PushRow({ push, live }: { push: Push; live: string | null }) {
  return <tr>
    <td>{push.what}</td>
    <td><code title={push.head}>{short(push.head)}</code></td>
    <td className="nowrap">{formatEventTime(push.at ?? undefined) || '—'}</td>
    <td>{push.result ? RESULT_WORDS[push.result] : live ?? '—'}</td>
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
      <thead><tr><th>Push</th><th>Commit</th><th>Built</th><th>Result</th></tr></thead>
      <tbody>{newestFirst.slice(0, newestFirst.length - hidden).map((push, index) =>
        <PushRow key={`${push.what} ${push.head}`} push={push} live={index === 0 ? live : null} />)}</tbody>
    </table></div>
    {hidden > 0 && <button type="button" className="btn-ghost sm" onClick={() => setWhole(true)}>Show {hidden} earlier {hidden === 1 ? 'push' : 'pushes'}</button>}
    {read && !pushes.some(push => push.head === read.headSha) && <p className="factory-note">
      The pull request was at <code>{short(read.headSha)}</code> when it was read, which is none of these pushes.</p>}
  </>;
}

/** What the factory pushed to the pull request in this attempt, the newest first, and how each push ended. */
export default function PushList({ item }: { item: StepItem }) {
  const { rows, problem } = usePlanRows(item);
  const { data, error } = useReviewFixes(item);
  const landFixes = item.events.filter(event => event.type === 'LAND_FIX_REQUESTED' && event.generation === item.generation).length;
  const pushes = pushesOf({ steps: rows, rounds: data?.rounds ?? [], runs: item.costs?.runs ?? [], generation: item.generation,
    execution: item.progress?.execution, landFixes });
  return <>
    <h4 className="sub-head">Pushes</h4>
    {error && <p className="prov-error" role="alert">The repair rounds could not be read{data && ' again'}, so a push can be missing: {error.message}</p>}
    {problem && <p className="factory-note">{problem}</p>}
    {pushes.length > 0 ? <Rows pushes={pushes} item={item} /> : <p className="factory-note">No push of this attempt is known yet.</p>}
    {landFixes > pushes.filter(push => push.what === 'Land fix').length && <p className="factory-note">A push of a land fix can be missing here.</p>}
  </>;
}

import { useState } from 'react';
import { Check, Clock, TriangleAlert, X } from 'lucide-react';
import { formatEventTime, formatShortTime } from '../../format';
import SoftPill, { type PillTone } from './SoftPill';
import type { StepItem } from './StepEvidence';
import { shortChecks, standingOf } from './pullRequestWords';
import { pushesOf, type Push, type PushResult } from './pushes';
import { usePlanRows } from './usePlanRows';
import { useReviewFixes } from './useReviewFixes';

const SHOWN = 3;
const ICONS: Partial<Record<PillTone, typeof Check>> = { good: Check, crit: X, iris: Clock, warn: TriangleAlert };

const short = (sha: string) => sha.slice(0, 7);

function PushRow({ push, live }: { push: Push; live: PushResult | null }) {
  const result = push.result ?? live;
  const Icon = result && ICONS[result.tone];
  return <li className="push-row">
    <code title={push.head}>{short(push.head)}</code>
    <span className="push-what">{push.what}</span>
    {result && <SoftPill tone={result.tone} icon={Icon && <Icon size={12} aria-hidden="true" />}>{result.label}</SoftPill>}
    <time dateTime={push.at} title={formatEventTime(push.at)}>{formatShortTime(push.at)}</time>
  </li>;
}

function Rows({ pushes, item }: { pushes: Push[]; item: StepItem }) {
  const [isWhole, setWhole] = useState(false);
  const newestFirst = [...pushes].reverse();
  const hidden = isWhole ? 0 : Math.max(0, pushes.length - SHOWN);
  const read = standingOf(item)?.isOpen ? item.pullRequestState : null;
  const live = read?.checks && newestFirst[0].head === read.headSha ? shortChecks(read.checks) : null;
  return <>
    <ul className="push-rows" aria-label="Pushes">{newestFirst.slice(0, newestFirst.length - hidden).map((push, index) =>
      <PushRow key={push.head} push={push} live={index === 0 ? live : null} />)}</ul>
    {hidden > 0 && <button type="button" className="text-btn push-more" onClick={() => setWhole(true)}>Show {hidden} earlier {hidden === 1 ? 'push' : 'pushes'}</button>}
    {read && !pushes.some(push => push.head === read.headSha) && <p className="factory-note">
      The pull request was at <code>{short(read.headSha)}</code> when Spire read it. A person pushed that commit, or Spire did not record its own push yet.</p>}
  </>;
}

/** What the factory pushed to the pull request in this attempt, the newest first, and how each push ended. */
export default function PushList({ item }: { item: StepItem }) {
  const { data, error } = useReviewFixes(item);
  const built = usePlanRows(item).rows.filter(({ state }) => state === 'passed' || state === 'empty').length;
  if (!item.pushes) return null;
  const pushes = pushesOf(item.pushes, data?.rounds ?? [], built);
  return <section className="pushes" aria-label="What the factory pushed">
    <div className="push-head">
      <h4>What the factory pushed</h4>
      {pushes.length > 0 && <span>{pushes.length === 1 ? '1 push' : `${pushes.length} pushes, newest first`}</span>}
    </div>
    {error && <p className="prov-error" role="alert">The repair rounds could not be read{data && ' again'}, so a push can be without its round or its result: {error.message}</p>}
    {pushes.length > 0 ? <Rows pushes={pushes} item={item} /> : <p className="factory-note">No push of this attempt is recorded.</p>}
  </section>;
}

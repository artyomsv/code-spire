import type { WorkItemDetail } from '../../api';
import { CircleHelp } from 'lucide-react';
import BigNumber from './BigNumber';
import CheckLogWarning from './CheckLogWarning';
import Fold from './Fold';
import CheckExplanation from './CheckExplanation';
import RoundRows from './RoundRows';
import { CostAmounts } from './WorkItemCost';
import { repairsUsed } from './repairsUsed';
import { plural, pushOf } from './roundWords';
import { costsOf, runIdsOf } from './runGroups';
import { useReviewFixes } from './useReviewFixes';
import type { ReviewFixView } from './workPreparationApi';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'events' | 'costs' | 'progress' | 'maxRepairs' | 'pushes'>;

/** Said once for all rounds: it warns about the review, not about one repair. */
function SameModel({ rounds }: { rounds: ReviewFixView[] }) {
  const same = rounds.filter(round => round.sameModel).length;
  if (same === 0) return null;
  const which = same === rounds.length ? '' : `In ${same} of ${rounds.length} rounds: `;
  return <p className="factory-note"><CircleHelp size={14} aria-hidden="true" />{' '}
    {which}The fixer and the reviewer use the same model, so the review can agree with a fix too easily.</p>;
}

/** What all rounds cost together; nothing while the page does not know every run of them, or the sum would be too small. An older server names only the last run of a round. */
function RoundsCost({ rounds, item }: { rounds: ReviewFixView[]; item: Item }) {
  const ids = rounds.flatMap(runIdsOf);
  const own = (item.costs?.runs ?? []).filter(run => ids.includes(run.runId));
  return rounds.every(round => round.runIds !== undefined) && ids.length > 0 && own.length === ids.length ? <CostAmounts costs={costsOf(own)} isShort /> : null;
}

function RoundCounts({ rounds, item }: { rounds: ReviewFixView[]; item: Item }) {
  const inState = (state: ReviewFixView['state']) => rounds.filter(round => round.state === state);
  const failed = inState('ci_failed').length;
  const handed = inState('handed');
  // Only the item's history can say that a handed round pushed nothing.
  const isNothingPushed = Array.isArray(item.pushes) && handed.every(round => !round.fixedHead && !pushOf(round, item.pushes));
  return <div className="numbers">
    <BigNumber value={rounds.length} label={rounds.length === 1 ? 'repair round' : 'repair rounds'} note={repairsUsed(item)} />
    {failed > 0 && <BigNumber value={failed} label="ended with failed CI" note="after the push" />}
    {handed.length > 0 && <BigNumber value={handed.length} label="handed to you" note={isNothingPushed && 'nothing was pushed'} />}
    <p className="numbers-end big"><RoundsCost rounds={rounds} item={item} /></p>
  </div>;
}

/**
 * Each round of the review fix loop of this attempt (artyomsv/code-spire#623): what it had to fix, how it ended, its
 * commit, time and cost. Read after a request or hand-off; re-read on the item's change notice.
 */
export default function ReviewFixRounds({ item }: { item: Item }) {
  const { hasRounds, data, error, current } = useReviewFixes(item);
  if (!hasRounds) return null;
  const problem = error ? <p className="prov-error" role="alert">Review fix rounds unavailable: {String(error)}</p> : null;
  if (!data) return problem ?? <p className="prov-note" role="status" aria-busy="true">Loading review fix rounds…</p>;
  const { rounds, logNotice } = data;
  const warning = logNotice && <CheckLogWarning notice={logNotice} />;
  const handoff = current && data.handedOver && data.handoff;
  const waiting = current && data.inProgress && rounds.find(round => round.waitingHead && round.state === 'fixing' && !round.superseded);
  const notice = handoff ? <>
    <p className="factory-note">Waiting for you on <code>{handoff.head.slice(0, 7)}</code></p>
    <ul className="round-targets">{handoff.checks.map(check => <li key={check.number}><CheckExplanation check={check} /></li>)}</ul>
  </> : waiting && waiting.waitingHead ? <p className="factory-note">
    Round {waiting.round} pushed <code>{waiting.waitingHead.slice(0, 7)}</code>. Waiting for fresh CI and review.
  </p> : null;
  if (rounds.length === 0) return <>{problem}{notice}{warning}</>;
  return <>
    {problem}
    {notice}
    <Fold title="Repair rounds" end={<>{plural(rounds.length, 'round')} · <RoundsCost rounds={rounds} item={item} /></>}>
      <RoundCounts rounds={rounds} item={item} />
      <RoundRows rounds={rounds} runs={item.costs?.runs ?? []} pushes={item.pushes} />
      {warning}
      <SameModel rounds={rounds} />
    </Fold>
  </>;
}

import type { WorkItemDetail } from '../../api';
import CheckLogWarning from './CheckLogWarning';
import RoundRows from './RoundRows';
import { useReviewFixes } from './useReviewFixes';
import type { ReviewFixView } from './workPreparationApi';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'events' | 'costs'>;

/** Said once for all rounds: it warns about the review, not about one repair. */
function SameModel({ rounds }: { rounds: ReviewFixView[] }) {
  const same = rounds.filter(round => round.sameModel).length;
  if (same === 0) return null;
  const which = same === rounds.length ? '' : `In ${same} of ${rounds.length} rounds: `;
  return <p className="prov-sub">{which}The fix and the review use the same model, so the review may agree with the fix too easily.</p>;
}

/**
 * Each round of the review fix loop of this attempt (artyomsv/code-spire#623): what it had to fix, how it ended, its
 * commit, time and cost. Read only when the attempt has a round; re-read on the item's change notice.
 */
export default function ReviewFixRounds({ item }: { item: Item }) {
  const { hasRounds, data, error } = useReviewFixes(item);
  if (!hasRounds) return null;
  const problem = error ? <p className="prov-error" role="alert">Review fix rounds unavailable: {String(error)}</p> : null;
  if (error || !data) return problem ?? <p className="prov-note" role="status" aria-busy="true">Loading review fix rounds…</p>;
  return <>
    {problem}
    {data.logNotice && <CheckLogWarning notice={data.logNotice} />}
    {data.rounds.length > 0 && <section className="repair-rounds" aria-label="Repair rounds">
      <h4 className="sub-head">Repair rounds <span className="count">{data.rounds.length}</span></h4>
      <SameModel rounds={data.rounds} />
      <RoundRows rounds={data.rounds} runs={item.costs?.runs ?? []} />
    </section>}
  </>;
}

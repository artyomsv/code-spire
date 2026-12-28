import type { ReactNode } from 'react';
import type { WorkItemDetail } from '../../api';
import WorkItemCost from './WorkItemCost';
import { WorkflowStatus } from './WorkItems';
import { itemReason, journeyCells, shownStatus } from './workJourney';
import { queueHint, queuePlace, queueText } from './workQueue';
import { stepState } from './stepWords';

/** Why the item stands where it does. One that waits for a build slot has started its phase, but nothing runs. */
function CurrentReason({ item }: { item: WorkItemDetail }) {
  const place = queuePlace(item);
  if (!place) return <p className="work-reason">{itemReason(item)}</p>;
  return <>
    <p className="work-reason">{queueText(place)}</p>
    <p className="factory-note">{queueHint(place)}</p>
  </>;
}

interface Props {
  item: WorkItemDetail;
  actions: ReactNode;
}

/**
 * Where the item stands and everything a person can do about it. It is outside the steps on purpose: whichever step is
 * open, a decision that waits must stay in sight.
 */
export default function ItemStatusBox({ item, actions }: Props) {
  const repairs = item.progress?.repairs;
  const allowed = item.maxRepairs;
  const cell = journeyCells(item).find(value => value.startsWith('now-'));
  return <section className={`status-box ${cell ? stepState(cell) : 'done'}`} aria-label="Where it stands">
    <div className="work-status">
      <WorkflowStatus status={shownStatus(item)} queue={queuePlace(item)} />
      <span>Total cost <WorkItemCost item={item} /></span>
      {repairs != null && allowed != null && <span>{repairs} of {allowed} repairs used</span>}
    </div>
    <CurrentReason item={item} />
    {actions}
  </section>;
}

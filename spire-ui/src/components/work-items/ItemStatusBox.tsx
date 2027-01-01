import type { ReactNode } from 'react';
import { Check, CircleSlash, Clock3, UserRound, X } from 'lucide-react';
import type { WorkItemDetail } from '../../api';
import AttentionBox, { type Appearance } from '../AttentionBox';
import WorkItemCost from './WorkItemCost';
import { closureDeliveries, deliveryOutcome } from './externalClosure';
import { standingTitle } from './standingWords';
import { itemReason, journeyCells } from './workJourney';
import { queueHint, queuePlace, queueText } from './workQueue';
import { stepState } from './stepWords';
import { useItemReview } from './useItemReview';

const APPEARANCES = new Map<string, Appearance>([
  ['editing', { tone: 'progress', icon: Clock3 }],
  ['missing', { tone: 'attention', icon: UserRound }],
  ['failed', { tone: 'failed', icon: X }],
  ['stopped', { tone: 'neutral', icon: CircleSlash }],
  ['done', { tone: 'done', icon: Check }],
]);
const UNKNOWN: Appearance = { tone: 'neutral', icon: Clock3 };

/** What the review waits for. A read that is older than the last push says nothing about the commit that waits now. */
function ChecksWait({ item }: { item: WorkItemDetail }) {
  const pushed = item.pushes?.[item.pushes.length - 1]?.head;
  const isCurrent = !pushed || pushed === item.pullRequestState?.headSha;
  const read = isCurrent ? item.pullRequestState : null;
  if (read?.conflict) return <p>The pull request conflicts with <code>{read.baseBranch}</code>, so its checks may not start.</p>;
  if (!read?.checks || read.checks.done >= read.checks.total) return <p>The review starts when the checks of the pull request finish.</p>;
  return <p>CI runs on commit <code>{read.headSha.slice(0, 7)}</code>. The review starts when CI passes. You do nothing now.</p>;
}

/** Why the item stands where it does. One that waits for a build slot has started its phase, but nothing runs. */
function CurrentReason({ item, isWaitingForChecks }: { item: WorkItemDetail; isWaitingForChecks: boolean }) {
  const place = queuePlace(item);
  if (place) return <><p>{queueText(place)}</p><p>{queueHint(place)}</p></>;
  if (!isWaitingForChecks) return <p className="work-reason">
    {itemReason(item)}
    {item.postNextAttemptAt && <> Next posting attempt at <time dateTime={item.postNextAttemptAt}>
      {new Date(item.postNextAttemptAt).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'long' })}
    </time>.</>}
  </p>;
  return <ChecksWait item={item} />;
}

function Repairs({ item }: { item: WorkItemDetail }) {
  const used = item.progress?.repairs;
  const allowed = item.maxRepairs;
  if (used == null || allowed == null) return null;
  return <p className={used >= allowed * 0.75 ? 'status-number near' : 'status-number'}><b>{used} of {allowed}</b> <span>repairs used</span></p>;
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
  const cell = item.workflowStatus === 'completed' ? undefined : journeyCells(item).find(value => value.startsWith('now-'));
  const state = cell === 'now-waiting' ? 'missing' : cell ? stepState(cell) : 'done';
  const isReviewing = item.phase === 'review' && item.workflowStatus === 'active';
  // Read whichever step is open: this box must not change its words when a person opens another step.
  const { own } = useItemReview(item, { isEnabled: isReviewing });
  const reviewStatus = isReviewing ? own?.status : undefined;
  // One box for every state: another element for "needs you" would remount the actions and lose what a person typed.
  return <AttentionBox label="Where it stands" appearance={APPEARANCES.get(state) ?? UNKNOWN}
    title={standingTitle(item, reviewStatus)}
    summary={<><CurrentReason item={item} isWaitingForChecks={reviewStatus === 'waiting_for_checks'} />
      {closureDeliveries(item).map(delivery => <p key={delivery.number}>{deliveryOutcome(delivery)}</p>)}
    </>}
    aside={<>
      <p className="status-number"><b><WorkItemCost item={item} isShort /></b> <span>total cost</span></p>
      <Repairs item={item} />
    </>}>
    <div className="status-actions">{actions}</div>
  </AttentionBox>;
}

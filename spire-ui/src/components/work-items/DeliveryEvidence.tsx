import type { WorkItemDetail } from '../../api';
import { safeHttpUrl } from '../../render';
import { workReason } from './workReasons';
import { deliveredPullRequest } from './workReviewApi';

type Item = Pick<WorkItemDetail, 'generation' | 'builds' | 'progress' | 'pullRequest'>;

/** Why a delivery waits: a silent build store, or a publisher that is not ready. No item event says it, so the build does. */
function DeliveryWait({ item }: { item: Item }) {
  const reason = (item.builds ?? []).find(build => build.generation === item.generation && build.deliveryReason)?.deliveryReason;
  return reason ? <p className="factory-note">{workReason(reason)}</p> : null;
}

/** The pull request of this attempt, also while a later build of it runs. */
function Delivery({ item }: { item: Item }) {
  const pr = deliveredPullRequest(item);
  if (!pr) return null;
  const name = pr.draft === true ? 'Draft pull request' : pr.draft === false ? 'Pull request' : 'Pull request · draft state unknown';
  const url = safeHttpUrl(pr.url);
  return <p className="factory-note">{name} #{pr.number}{url && <> · <a href={url} target="_blank" rel="noreferrer">Open pull request</a></>}</p>;
}

/** What the Deliver step shows: why the delivery waits, and the pull request that it made. */
export default function DeliveryEvidence({ item }: { item: Item }) {
  return <><DeliveryWait item={item} /><Delivery item={item} /></>;
}

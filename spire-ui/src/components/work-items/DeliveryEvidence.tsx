import PullRequestCard from './PullRequestCard';
import PushList from './PushList';
import type { StepItem } from './StepEvidence';
import { workReason } from './workReasons';
import { deliveredPullRequest } from './workReviewApi';

/** Why a delivery waits: a silent build store, or a publisher that is not ready. No item event says it, so the build does. */
function DeliveryWait({ item }: { item: StepItem }) {
  const reason = (item.builds ?? []).find(build => build.generation === item.generation && build.deliveryReason)?.deliveryReason;
  return reason ? <p className="factory-note">{workReason(reason)}</p> : null;
}

/** What the Deliver step shows: why the delivery waits, the pull request that it made, and what was pushed to it. */
export default function DeliveryEvidence({ item }: { item: StepItem }) {
  const pullRequest = deliveredPullRequest(item);
  return <>
    <DeliveryWait item={item} />
    {pullRequest && <><PullRequestCard item={item} pullRequest={pullRequest} /><PushList item={item} /></>}
  </>;
}

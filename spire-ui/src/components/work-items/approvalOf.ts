import type { WorkItemDetail } from '../../api';

type Decided = Pick<WorkItemDetail, 'generation' | 'events' | 'preparation'>;

/**
 * The newest plan decision of this attempt, when it is an approval of the plan that the page shows. An event that names no
 * attempt proves nothing, and a plan that was written after the approval is not approved by it.
 *
 * `shown` is the digest of the plan on the page. The page reads that text apart from the item, so it can be newer than the
 * item's history. The gate of a written plan names the digest; that of a reused plan names the preparation, which holds it.
 */
export function planApprovalOf(item: Decided, shown: string | undefined) {
  const own = item.events.filter(event => event.generation === item.generation);
  const newest = own.filter(event => event.type === 'GATE_RESOLVED' && event.phase === 'plan').sort((left, right) => right.sequence - left.sequence)[0];
  if (newest?.gateState !== 'APPROVED') return null;
  if (own.some(event => event.type === 'DRAFT_ARTIFACT_WRITTEN' && event.sequence > newest.sequence)) return null;
  const isOfShown = shown === undefined || newest.gateArtifact === shown || item.preparation?.plan.sha256 === shown;
  return isOfShown ? newest : null;
}

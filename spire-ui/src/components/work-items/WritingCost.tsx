import type { WorkItemDetail } from '../../api';
import { CostAmounts } from './WorkItemCost';
import { costsOf } from './runGroups';

interface Props {
  item: Pick<WorkItemDetail, 'costs' | 'generation'>;
  kind: 'SPEC' | 'PLAN';
}

/** What this attempt paid to write a text; nothing when no run of it is known, or when a run does not name its attempt. */
export default function WritingCost({ item, kind }: Props) {
  const ofKind = (item.costs?.runs ?? []).filter(run => run.kind === kind);
  if (ofKind.some(run => run.generation == null)) return null;
  const runs = ofKind.filter(run => run.generation === item.generation);
  return runs.length > 0 ? <CostAmounts costs={costsOf(runs)} isShort /> : null;
}

import type { WorkItemCosts } from './workItemTypes';
import { apiCost, seatCost } from '../../costDisplay';
import CostText, { CostPair } from '../CostText';
import type { WorkItemRow } from './workJourney';

/** What some work cost, spent money first and a seat's API price under it. */
export function CostAmounts({ costs }: { costs?: WorkItemCosts }) {
  if (!costs) return <CostText cost={{ text: '—', title: 'Work item cost unavailable', tone: 'plain' }} />;

  const { seatCalls, apiCalls, listCostMillicents, unlistedSeatCalls, unpricedApiCalls } = costs.seatCost;
  const seat = seatCalls > 0 ? seatCost(listCostMillicents, unlistedSeatCalls) : null;
  if (apiCalls === 0) {
    return <CostText cost={seat ?? { text: '—', title: 'No charges recorded yet', tone: 'plain' }} />;
  }
  return <CostPair cost={apiCost(costs.costMillicents, unpricedApiCalls, 'Work item API spend')} seat={seat} />;
}

/** Usage can be unknown even when the subscription price is known. */
export default function WorkItemCost({ item }: { item: WorkItemRow }) {
  return <>
    <CostAmounts costs={item.costs} />
    {item.progress?.usageUnknown && <> <span className="chip warn" title="A run reported usage that has no price">unknown</span></>}
  </>;
}

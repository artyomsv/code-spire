import type { WorkItemCosts } from './workItemTypes';
import { apiCost, seatCost, shortened } from '../../costDisplay';
import CostText, { CostPair } from '../CostText';
import type { WorkItemRow } from './workJourney';

interface AmountProps {
  costs?: WorkItemCosts;
  /** To the cent, except less than a cent; the tooltip has the exact amount. */
  isShort?: boolean;
}

/** What some work cost, spent money first and a seat's API price under it. */
export function CostAmounts({ costs, isShort = false }: AmountProps) {
  if (!costs) return <CostText cost={{ text: '—', title: 'Work item cost unavailable', tone: 'plain' }} />;

  const { seatCalls, apiCalls, listCostMillicents, unlistedSeatCalls, unpricedApiCalls } = costs.seatCost;
  const seat = seatCalls > 0 ? seatCost(listCostMillicents, unlistedSeatCalls) : null;
  const seatShown = seat && isShort ? shortened(seat, listCostMillicents) : seat;
  if (apiCalls === 0) {
    return <CostText cost={seatShown ?? { text: '—', title: 'No charges recorded yet', tone: 'plain' }} />;
  }
  const spent = apiCost(costs.costMillicents, unpricedApiCalls, 'Work item API spend');
  return <CostPair cost={isShort ? shortened(spent, costs.costMillicents) : spent} seat={seatShown} />;
}

/** Usage can be unknown even when the subscription price is known. */
export default function WorkItemCost({ item, isShort = false }: { item: WorkItemRow; isShort?: boolean }) {
  return <>
    <CostAmounts costs={item.costs} isShort={isShort} />
    {item.progress?.usageUnknown && <> <span className="chip warn" title="A run reported usage that has no price">unknown</span></>}
  </>;
}

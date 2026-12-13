import type { CostDisplay } from '../costDisplay';

interface Props {
  cost: CostDisplay;
}

/** One total, in the colour its amount and its payer give it, with the words in the tooltip. */
export default function CostText({ cost }: Props) {
  return (
    <span className={`cost cost-${cost.tone}`} title={cost.title}>
      {cost.text}
    </span>
  );
}

interface CostPairProps {
  cost: CostDisplay;
  /** A seat's API price beside real spend; null or absent when there is only one price. */
  seat?: CostDisplay | null;
}

/** Spent money with a seat's API price in blue under it, so the column is as wide as one price. */
export function CostPair({ cost, seat }: CostPairProps) {
  return (
    <span className="cost-pair">
      <CostText cost={cost} />
      {seat && <span className="cost-pair-seat"><CostText cost={seat} /></span>}
    </span>
  );
}

import type { ReactNode } from 'react';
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
  /** Each price's model icon, shown beside it only where the Model column is hidden (index.css, `.cost-mark`). */
  marks?: { cost: ReactNode; seat: ReactNode };
}

/**
 * Spent money with a seat's API price in blue under it, so two prices take the width of one. Where `marks` show, each
 * line is wider by its icon.
 */
export function CostPair({ cost, seat, marks }: CostPairProps) {
  return (
    <span className="cost-pair">
      <span className="cost-line">
        {marks && <span className="cost-mark">{marks.cost}</span>}
        <CostText cost={cost} />
      </span>
      {seat && (
        <span className="cost-line cost-pair-seat">
          {marks && <span className="cost-mark">{marks.seat}</span>}
          <CostText cost={seat} />
        </span>
      )}
    </span>
  );
}

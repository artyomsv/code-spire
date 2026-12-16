import type { ReviewSummary } from '../api';
import { isPaidBothWays, payerWords, reviewCost, reviewSeatPart } from '../costDisplay';
import { llmIcon } from '../render';
import type { ModelBadge } from '../reviewPayers';
import { CostPair } from './CostText';

/** The model behind each price of a review paid both ways; null with one payer, or when an older server names none. */
function bothModels(r: ReviewSummary): { api: ModelBadge; seat: ModelBadge } | null {
  const api = r.payerModels?.api;
  const seat = r.payerModels?.seat;
  return isPaidBothWays(r) && api && seat ? { api, seat } : null;
}

const iconOf = (badge: ModelBadge) => llmIcon(badge.model, badge.llmType);

/**
 * The model's icon; for a review paid both ways, the API key's model over the seat's, in the order of its two prices.
 * One model behind both prices is one icon, whatever name each charge recorded.
 */
export function modelIcons(r: ReviewSummary) {
  const both = bothModels(r);
  if (!both || both.api.modelId === both.seat.modelId) return llmIcon(r.model, r.llmType);
  return <>{iconOf(both.api)}{iconOf(both.seat)}</>;
}

/**
 * A row's cost. Two prices say in `sr-only` words what each one is, because their colour and tooltips reach neither a
 * screen reader nor a keyboard; `RowFocusSummary` shows the same words on keyboard focus.
 */
export function costCell(r: ReviewSummary) {
  const seat = reviewSeatPart(r);
  if (!seat) return <CostPair cost={reviewCost(r)} />;
  const both = bothModels(r);
  const marks = both ? { cost: iconOf(both.api), seat: iconOf(both.seat) } : undefined;
  return (
    <>
      <span aria-hidden="true"><CostPair cost={reviewCost(r)} seat={seat} marks={marks} /></span>
      <span className="sr-only">{payerWords(r).join('; ')}</span>
    </>
  );
}

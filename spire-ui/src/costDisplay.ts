import type { ReviewSummary, RunCost } from './api';
import { formatCost, formatShortCost, formatWholeCost } from './money';

/** `seat` is a price nobody pays; the other colours grade real API spend. */
export type CostTone = 'plain' | 'seat' | 'yellow' | 'orange' | 'red';

export interface CostDisplay {
  text: string;
  /** The tooltip. It says in words what the colour says, because colour is never the only sign. */
  title: string;
  tone: CostTone;
}

const MILLICENTS_PER_DOLLAR = 100_000;
const YELLOW_ABOVE = 5 * MILLICENTS_PER_DOLLAR;
const ORANGE_ABOVE = 20 * MILLICENTS_PER_DOLLAR;
const RED_ABOVE = 50 * MILLICENTS_PER_DOLLAR;

const UNKNOWN_COST = '—';
export const INCLUDED = 'Included in subscription';

/** The colour of a real total. Exactly $5, $20 or $50 keeps the lower colour. */
export function apiTone(millicents: number): CostTone {
  if (millicents > RED_ABOVE) return 'red';
  if (millicents > ORANGE_ABOVE) return 'orange';
  if (millicents > YELLOW_ABOVE) return 'yellow';
  return 'plain';
}

/** What seat-paid work would have cost. `unlisted` counts the calls the sum leaves out. */
export function seatCost(listCostMillicents: number, unlisted: number): CostDisplay {
  if (unlisted === 0) {
    const amount = formatCost(listCostMillicents);
    return { text: amount, title: `${INCLUDED}. API price: ${amount}`, tone: 'seat' };
  }
  const reason = `${unlisted} call(s) could not be priced`;
  if (listCostMillicents === 0) return { text: UNKNOWN_COST, title: `${INCLUDED}. ${reason}`, tone: 'plain' };
  const amount = formatCost(listCostMillicents);
  return { text: `${amount}*`, title: `${INCLUDED}. API price: ${amount}; ${reason}, so this is partial`, tone: 'seat' };
}

/**
 * Real spend. The sum is 0 when every charge came back unpriced as well as when a model is really free, so a zero beside
 * unpriced calls is unknown and never "$0.000".
 */
export function apiCost(millicents: number, unpriced: number, title = 'Review cost'): CostDisplay {
  const tone = apiTone(millicents);
  if (unpriced === 0) return { text: formatCost(millicents), title, tone };
  const reason = `${unpriced} call(s) could not be priced`;
  if (millicents === 0) return { text: UNKNOWN_COST, title: reason, tone };
  return { text: `${formatCost(millicents)}*`, title: `${reason} — this total is partial`, tone };
}

/** The same cost to the cent, with the exact amount in the tooltip. A cost that is not known stays as it is. */
export function shortened(cost: CostDisplay, millicents: number): CostDisplay {
  if (cost.text === UNKNOWN_COST) return cost;
  const [rounded, exact] = [formatCost(millicents), formatWholeCost(millicents)];
  return { ...cost, text: cost.text.replace(rounded, () => formatShortCost(millicents)),
    title: cost.title.includes(rounded) ? cost.title.replace(rounded, () => exact) : `${cost.title}: ${exact}` };
}

/**
 * A review's cost: its real spend, or its API price when only a seat paid. `model` is blank exactly when no charge has
 * landed yet.
 */
export function reviewCost(r: ReviewSummary): CostDisplay {
  if (!r.model) return { text: UNKNOWN_COST, title: 'No charges recorded yet', tone: 'plain' };
  const seat = r.seatCost;
  if (!seat || seat.seatCalls === 0) return apiCost(r.costMillicents, r.unpricedCalls);
  if (seat.apiCalls === 0) return seatCost(seat.listCostMillicents, seat.unlistedSeatCalls);
  return apiCost(r.costMillicents, seat.unpricedApiCalls);
}

/** True when an API key and a seat both paid for calls of this review. */
export function isPaidBothWays(r: ReviewSummary): boolean {
  return !!r.seatCost && r.seatCost.seatCalls > 0 && r.seatCost.apiCalls > 0;
}

/** The seat's part of a review paid both ways, shown under `reviewCost`; null for a review with one payer. */
export function reviewSeatPart(r: ReviewSummary): CostDisplay | null {
  if (!r.seatCost || !isPaidBothWays(r)) return null;
  return seatCost(r.seatCost.listCostMillicents, r.seatCost.unlistedSeatCalls);
}

/** A payer's total in words. A partial one is named a subtotal: the calls it leaves out can cost any amount. */
function totalInWords(cost: CostDisplay): string {
  if (cost.text === UNKNOWN_COST) return 'an unknown amount';
  if (!cost.text.endsWith('*')) return `a total of ${cost.text}`;
  return `a subtotal of about ${cost.text.slice(0, -1)} for priced calls (other calls have no price)`;
}

/**
 * What the two prices of a review paid both ways mean, one sentence per payer; empty for a review with one payer. A
 * total can span several models, so the model is named as the latest one and never as what the money was spent on.
 */
export function payerWords(r: ReviewSummary): string[] {
  const seat = reviewSeatPart(r);
  if (!seat) return [];
  const latest = (model?: string) => (model ? `, latest model ${model}` : '');
  return [
    `API key spent ${totalInWords(reviewCost(r))}${latest(r.payerModels?.api?.model)}`,
    `Subscription seat used ${totalInWords(seat)} at API price, not spent${latest(r.payerModels?.seat?.model)}`,
  ];
}

/** A run's total. `listCost` is present exactly when a seat paid; its null figure means no API price is known. */
export function runCost(cost: RunCost, listCost?: RunCost | null): CostDisplay {
  if (listCost) {
    if (listCost.millicents === null) {
      return { text: UNKNOWN_COST, title: `${INCLUDED}. API price not known`, tone: 'plain' };
    }
    return seatCost(listCost.millicents, 0);
  }
  if (cost.millicents === null) return { text: UNKNOWN_COST, title: 'Cost not known', tone: 'plain' };
  return { text: formatCost(cost.millicents), title: 'Run cost', tone: apiTone(cost.millicents) };
}

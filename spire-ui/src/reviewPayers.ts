/** What a review's seat-paid calls would have cost on an API key. `unlistedSeatCalls` are missing from that sum. */
export interface SeatCost {
  seatCalls: number;
  apiCalls: number;
  listCostMillicents: number;
  unlistedSeatCalls: number;
  // The unpriced calls that are real spend; `unpricedCalls` counts a seat call that reported nothing too.
  unpricedApiCalls: number;
}

export interface ModelBadge {
  model: string; // the name the charge recorded
  modelId: string; // the model that name stands for: an alias and its model have the same one
  llmType: string; // as ReviewSummary.llmType
}

/** The newest model of each payer, null for one that paid for nothing. */
export interface PayerModels {
  api: ModelBadge | null;
  seat: ModelBadge | null;
}

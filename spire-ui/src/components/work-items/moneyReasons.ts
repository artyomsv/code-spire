import { TOKEN_TYPE_LABEL } from '../../llmPricing';

/**
 * A reason may carry its own payload after a colon: "model_pricing_incomplete:CACHED_INPUT,REASONING"
 * names the token types nobody priced. The types ride with the reason because the screen that shows it
 * has no second call to make, and "pricing" alone sent operators to re-enter rates they already had.
 */
export function pricingSentence(types: string): string {
  const named = types.split(',').filter(Boolean)
    .map(type => TOKEN_TYPE_LABEL[type as keyof typeof TOKEN_TYPE_LABEL] ?? type).join(', ');
  return named
    ? `The build model has no price for ${named}, and this harness reports those. Enter each rate in`
      + ' Settings → AI providers → Models, or mark the type as one this vendor does not bill.'
    : 'The build model cannot price what this harness reports.';
}

/** "key_budget_reached:2027-01-01" carries the day the first budget starts again. */
export function budgetSentence(day: string): string {
  return 'No API key that could pay for this run can be used now, and at least one has reached its budget.'
    + (day ? ` The first budget starts again on ${day} (UTC).` : '')
    + ' Raise a budget in Settings → AI providers to continue.';
}

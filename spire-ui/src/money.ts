// Money helpers. All amounts are millicents (1/100,000 dollar) per the money rule.

/**
 * A cost (millicents) as a display string.
 *
 * `null` and a zero are deliberately different: null means the call could not be priced, while zero
 * is an operator's assertion that an UNMETERED model costs nothing to call. Collapsing them — as this
 * function used to, treating `0` as "unpriced" — is the conflation the charge ledger was built to
 * remove.
 */
export function formatCost(millicents: number | null): string {
  if (millicents === null || millicents === undefined) {
    return '—';
  }
  return `$${(millicents / 100_000).toFixed(3)}`;
}

/** A cost to the cent, for a table that a person scans. Less than a cent keeps all its digits, or it would read as free. */
export function formatShortCost(millicents: number): string {
  return millicents > 0 && millicents < 1_000 ? formatWholeCost(millicents) : `$${(millicents / 100_000).toFixed(2)}`;
}

/**
 * A cost to the last millicent, for a number that a person confirms: `formatCost` shows $20.000 for 2,000,000 and
 * for 2,000,001. The digits come from whole numbers, because a division rounds a very large amount.
 */
export function formatExactCost(millicents: number): string {
  const fraction = millicents % 100_000;
  return `$${(millicents - fraction) / 100_000}.${String(fraction).padStart(5, '0')}`;
}

/** The exact cost without the zeros that say nothing: $0.69 and $5.00001. */
export function formatWholeCost(millicents: number): string {
  return formatExactCost(millicents).replace(/0{1,3}$/, '');
}

/** Model price: dollars per 1M tokens -> millicents per 1M tokens (integer storage). */
export function dollarsToMillicentsPerMillion(dollars: number): number {
  return Math.round(dollars * 100_000);
}

/** Model price: millicents per 1M tokens -> dollars per 1M tokens (for display/editing). */
export function millicentsPerMillionToDollars(millicents: number): number {
  return millicents / 100_000;
}

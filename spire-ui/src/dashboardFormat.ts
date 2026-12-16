// Number words for the dashboard. Money stays formatCost (money.ts); these are counts.

/** 950, 12.4k, 3.21M, 1.05B. */
export function compactTokens(n: number): string {
  if (n < 1_000) return String(n);
  if (n < 1_000_000) return `${(n / 1_000).toFixed(n < 10_000 ? 2 : 1)}k`;
  if (n < 1_000_000_000) return `${(n / 1_000_000).toFixed(2)}M`;
  return `${(n / 1_000_000_000).toFixed(2)}B`;
}

/** "+12 % vs previous", "−3 % vs previous", "new" when the previous period had none, null when both are zero. */
export function changeWord(now: number, before: number): string | null {
  if (now === 0 && before === 0) return null;
  if (before === 0) return 'new this period';
  const pct = Math.round(((now - before) / before) * 100);
  if (pct === 0) return 'same as previous';
  return `${pct > 0 ? '+' : '−'}${Math.abs(pct)} % vs previous`;
}

export function share(part: number, whole: number): number {
  return whole <= 0 ? 0 : part / whole;
}

export function percent(fraction: number): string {
  return `${Math.round(fraction * 100)} %`;
}

/** The token types, in the fixed order every chart draws them, each with its series slot. */
export const TOKEN_TYPES = [
  { type: 'INPUT', label: 'Input', series: 1 },
  { type: 'CACHED_INPUT', label: 'Cached', series: 3 },
  { type: 'CACHE_WRITE', label: 'Cache write', series: 7 },
  { type: 'OUTPUT', label: 'Output', series: 2 },
  { type: 'REASONING', label: 'Reasoning', series: 5 },
  { type: 'TOTAL', label: 'Not split', series: 0 },
] as const;

export const seriesColor = (slot: number): string => (slot === 0 ? 'var(--muted)' : `var(--series-${slot})`);

export function tokenColor(type: string): string {
  return seriesColor(TOKEN_TYPES.find(t => t.type === type)?.series ?? 0);
}

export function tokenLabel(type: string): string {
  return TOKEN_TYPES.find(t => t.type === type)?.label ?? type;
}

/** The step a call was charged under, in words. */
export const KIND_LABEL: Record<string, string> = {
  REVIEW: 'Review', RECONCILE: 'Re-review', FOLLOWUP: 'Reply', VERIFY: 'Verify',
  SPEC: 'Specification', PLAN: 'Plan', BUILD: 'Build', FIX: 'Fix',
};

/**
 * The largest value, and at least `floor`. A loop, not `Math.max(...values)`: spreading a long list passes one
 * argument per row, and past the engine's argument limit the call throws instead of drawing the chart.
 */
export function largest(values: Iterable<number>, floor: number): number {
  let most = floor;
  for (const value of values) if (value > most) most = value;
  return most;
}

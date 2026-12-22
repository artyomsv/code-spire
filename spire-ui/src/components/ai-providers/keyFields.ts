import type { KeyInput, KeyView } from './aiProvidersApi';

// What the key panel types and what the server gets of it. The secret is in neither: it stays in its input.

const MILLICENTS_PER_USD = 100_000;
const MILLICENTS_PER_CENT = 1_000;

export interface KeyFields {
  label: string;
  budget: string;
  resetDay: string;
}

export type KeySettings = Omit<KeyInput, 'apiKey' | 'baseUrl'>;

export function fieldsOf(initial: KeyView | null): KeyFields {
  return {
    label: initial?.label ?? '',
    budget: budgetText(initial?.budget.limitMillicents ?? null),
    resetDay: String(initial?.budget.resetDay ?? 1),
  };
}

/** A stored budget as dollars. It keeps every digit, so an amount finer than a cent is never rounded unseen. */
function budgetText(millicents: number | null): string {
  if (millicents === null) return '';
  const whole = Math.floor(millicents / MILLICENTS_PER_USD);
  const fraction = String(millicents % MILLICENTS_PER_USD).padStart(5, '0').replace(/0{1,3}$/, '');
  return `${whole}.${fraction}`;
}

/** The typed dollars as millicents, in whole numbers only. Null is no budget; undefined is not an amount. */
function budgetOf(text: string): number | null | undefined {
  const typed = text.trim();
  if (typed === '') return null;
  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(typed);
  if (!match) return undefined;
  const cents = Number((match[2] ?? '').padEnd(2, '0'));
  const millicents = Number(match[1]) * MILLICENTS_PER_USD + cents * MILLICENTS_PER_CENT;
  // The server takes no budget of 0.
  return millicents > 0 && Number.isSafeInteger(millicents) ? millicents : undefined;
}

/**
 * The budget to send; undefined when it cannot be sent. An amount nobody touched goes back as it was read, also one the
 * field would refuse when typed. One above the safe integers was already rounded by the read, so it does not go back.
 */
export function budgetToSend(text: string, initial: KeyView | null): number | null | undefined {
  const stored = initial?.budget.limitMillicents ?? null;
  if (text !== budgetText(stored)) return budgetOf(text);
  return stored === null || Number.isSafeInteger(stored) ? stored : undefined;
}

export function resetDayOf(text: string): number | undefined {
  const day = /^\d{1,2}$/.test(text.trim()) ? Number(text.trim()) : 0;
  return day >= 1 && day <= 31 ? day : undefined;
}

/** What the server gets beside the secret, or null while a field cannot be sent. */
export function settingsOf(fields: KeyFields, initial: KeyView | null, secretTyped: boolean): KeySettings | null {
  const label = fields.label.trim();
  const budgetMillicents = budgetToSend(fields.budget, initial);
  const budgetResetDay = resetDayOf(fields.resetDay);
  if (!label || (!initial && !secretTyped) || budgetMillicents === undefined || budgetResetDay === undefined) return null;
  return { label, budgetMillicents, budgetResetDay };
}

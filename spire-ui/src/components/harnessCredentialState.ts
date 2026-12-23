export interface MemberStateInput {
  authMode?: string;
  enabled: boolean;
  identified?: boolean;
  rateLimitedUntil: string | null;
  rejectedAt: string | null;
  /** The key's provider has an address the key was not accepted at. Never set for a seat. */
  waitsForCheck?: boolean;
  /** The key spent its budget for this period. Never set for a seat. */
  budgetReached?: boolean;
  /** The key's provider is switched off, so the key pays for nothing. Never set for a seat. */
  providerOff?: boolean;
}

export interface MemberState {
  label: string;
  tone: string;
  /** When a resting member returns; absent in every other state. */
  until?: string;
}

/** What the row is doing right now, in the order that decides what an operator can act on. */
export function memberState(member: MemberStateInput): MemberState {
  // A refused seat cannot be renewed: only a new sign-in brings it back (seat renewal, 2026-10-08).
  if (member.rejectedAt && member.authMode === 'SUBSCRIPTION') return { label: 'Sign in again', tone: 'chip danger' };
  if (member.rejectedAt) return { label: 'Rejected', tone: 'chip danger' };
  // Before a rest: a rest ends alone, and this needs a person.
  if (member.enabled && member.waitsForCheck) return { label: 'Address changed', tone: 'chip warn' };
  if (member.rateLimitedUntil && new Date(member.rateLimitedUntil) > new Date()) {
    return { label: 'Resting', tone: 'chip warn', until: member.rateLimitedUntil };
  }
  if (!member.enabled) return { label: 'Switched off', tone: 'chip' };
  if (member.budgetReached) return { label: 'Budget reached', tone: 'chip warn' };
  if (member.providerOff) return { label: 'Provider is off', tone: 'chip warn' };
  // A seat whose account is unknown could be a second seat on one account, so no build uses it.
  if (member.authMode === 'SUBSCRIPTION' && member.identified === false) return { label: 'Sign in again', tone: 'chip warn' };
  if (member.authMode === 'SUBSCRIPTION') return { label: 'Ready · subscription', tone: 'chip ok' };
  return { label: 'Available', tone: 'chip ok' };
}

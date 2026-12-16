export interface MemberStateInput {
  authMode?: string;
  enabled: boolean;
  identified?: boolean;
  rateLimitedUntil: string | null;
  rejectedAt: string | null;
}

export interface MemberState { label: string; tone: string }

/** What the row is doing right now, in the order that decides what an operator can act on. */
export function memberState(member: MemberStateInput): MemberState {
  // A refused seat cannot be renewed: only a new sign-in brings it back (seat renewal, 2026-10-08).
  if (member.rejectedAt && member.authMode === 'SUBSCRIPTION') return { label: 'Sign in again', tone: 'chip danger' };
  if (member.rejectedAt) return { label: 'Rejected', tone: 'chip danger' };
  if (member.rateLimitedUntil && new Date(member.rateLimitedUntil) > new Date()) return { label: 'Resting', tone: 'chip warn' };
  if (!member.enabled) return { label: 'Switched off', tone: 'chip' };
  // A seat whose account is unknown could be a second seat on one account, so no build uses it.
  if (member.authMode === 'SUBSCRIPTION' && member.identified === false) return { label: 'Sign in again', tone: 'chip warn' };
  if (member.authMode === 'SUBSCRIPTION') return { label: 'Ready · subscription', tone: 'chip ok' };
  return { label: 'Available', tone: 'chip ok' };
}

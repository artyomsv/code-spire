export interface ActionLink {
  label: string;
  to: string;
}

export interface NextAction {
  label: string;
  /** A route inside the dashboard. */
  to: string;
  /** The same decision on the item page, for a person who wants the whole item beside it. */
  page?: ActionLink;
}

/** An item's page, open on the step whose decision waits. */
export function decisionPage(id: string, phase: string): ActionLink {
  const label = phase === 'plan' ? 'Open the plan' : phase === 'spec' ? 'Open the specification' : 'Open the item';
  return { label, to: `/work-items/${encodeURIComponent(id)}?step=${encodeURIComponent(phase)}` };
}

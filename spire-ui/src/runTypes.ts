/**
 * What a run cost, or the honest statement that nobody knows.
 *
 * `millicents` is null when unknown — not charged yet, not priceable, or no usage reported. The
 * server refuses to collapse that into zero (ADR-023) and `formatCost` renders it as an em dash,
 * so the distinction survives all the way to the screen.
 */
export interface RunCost {
  millicents: number | null;
}

export interface RunSpend {
  priced: number;
  unpricedLines: number;
  tokensByType: Record<string, number>;
  listCost?: RunCost | null;
}

/**
 * A failed run's cause in words, and what is known beside it. Each part is null when nobody recorded it, which is every
 * part of a run from before they were recorded. `message` is the vendor's own text and is not trusted.
 */
export interface RunFailure {
  code: string;
  title: string;
  reportedCode: string | null;
  message: string | null;
  sessionId: string | null;
  requestId: string | null;
  /** Whether a commit of the run reached the forge; null when it is not known. */
  pushed: boolean | null;
  /** False only for a cause that is always before the agent's first model call. */
  agentMayHaveSpent: boolean;
}

export interface RunEvent {
  runId: string;
  sequence: number;
  at: string;
  kind: string;
  text: string;
  error: boolean;
}

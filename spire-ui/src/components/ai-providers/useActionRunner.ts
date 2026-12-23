import { useState } from 'react';

/** What an action says when the server answered. An answer can still be bad news. */
export interface Outcome {
  text: string;
  bad?: boolean;
}

export const done = (text: string): Outcome => ({ text });

/**
 * Runs the actions of a table's rows one at a time, each with what happened as text.
 *
 * @param refresh re-reads what an action can change; called after each one the server answered
 * @param textOf  a failure as a sentence
 */
export function useActionRunner(refresh: () => Promise<void>, textOf: (failure: unknown) => string) {
  const [busy, setBusy] = useState(false);
  /** The row whose action waits for a vendor, so its button can say so. */
  const [waitingFor, setWaitingFor] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<Outcome | null>(null);

  async function run(action: () => Promise<Outcome>, waitsFor: string | null = null) {
    setBusy(true);
    setWaitingFor(waitsFor);
    setOutcome(null);
    try {
      setOutcome(await action());
      void refresh();
    } catch (failure) {
      setOutcome({ text: textOf(failure), bad: true });
    } finally {
      setBusy(false);
      setWaitingFor(null);
    }
  }

  return { busy, waitingFor, outcome, run };
}

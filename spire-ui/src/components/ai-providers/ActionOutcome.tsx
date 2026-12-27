import type { Outcome } from './useActionRunner';

/** What the last action of a table's rows did, above the table. */
export default function ActionOutcome({ outcome }: { outcome: Outcome | null }) {
  if (!outcome) return null;
  return outcome.bad
    ? <p className="prov-error ai-line" role="alert">{outcome.text}</p>
    : <p className="prov-note" role="status">{outcome.text}</p>;
}

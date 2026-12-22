import { useState } from 'react';

interface DeleteInRowProps {
  label: string;
  /** What is lost for good, said before the operator confirms. */
  warning: string;
  busy: boolean;
  /** This visit's read answered, so the row is what the operator thinks it is. */
  current: boolean;
  onDelete: () => Promise<void>;
}

/** Deletes a switched-off key or seat, and asks in the row first: the stored secret is erased for good. */
export default function DeleteInRow({ label, warning, busy, current, onDelete }: DeleteInRowProps) {
  const [asking, setAsking] = useState(false);
  if (!asking) {
    return (
      <button className="btn-ghost sm danger" type="button" disabled={busy || !current}
        aria-label={`Delete ${label}`} onClick={() => setAsking(true)}>Delete</button>
    );
  }
  return (
    <>
      <span className="prov-sub">{warning}</span>
      <button className="btn-ghost sm danger" type="button" disabled={busy || !current}
        aria-label={`Delete it: ${label}`} onClick={() => void onDelete().then(() => setAsking(false))}>
        Delete it
      </button>
      <button className="btn-ghost sm" type="button" disabled={busy} aria-label={`Keep ${label}`}
        onClick={() => setAsking(false)}>Keep</button>
    </>
  );
}

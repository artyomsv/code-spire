import SidePanel from '../SidePanel';

const UNCONFIRMED = 'Could not confirm the current decision. Close the panel and open it again.';

interface ClosedProps {
  error: string;
  /** A read or an answer is still out, so a replacement may yet arrive. */
  checking: boolean;
  busy: boolean;
  onClose: () => void;
}

/** The decision this panel showed was answered, expired or replaced, and no replacement is known yet. */
export function DecisionClosed({ error, checking, busy, onClose }: ClosedProps) {
  return <SidePanel title="Decision closed" busy={busy} onClose={onClose}
    actions={<button className="btn-ghost" type="button" disabled={busy} onClick={onClose}>Close</button>}>
    <p className="prov-error" role="alert">{error}</p>
    <p className="prov-note">{checking ? 'Checking for a new decision…' : UNCONFIRMED}</p>
  </SidePanel>;
}

interface ReplacedProps {
  phase: string;
  title: string | null;
  error: string;
  readFailed: boolean;
  reading: boolean;
  busy: boolean;
  onReview: () => void;
  onClose: () => void;
}

/** A new decision replaced the one on screen. It opens only on request, with an empty form. */
export function DecisionReplaced({ phase, title, error, readFailed, reading, busy, onReview, onClose }: ReplacedProps) {
  return <SidePanel title="Decision replaced" subtitle={title} busy={busy} onClose={onClose}
    actions={<>
      {!readFailed && <button className="btn" type="button" disabled={busy || reading} onClick={onReview}>
        Review the new {phase} decision</button>}
      <button className="btn-ghost" type="button" disabled={busy} onClick={onClose}>Close</button>
    </>}>
    {error && <p className="prov-error" role="alert">{error}</p>}
    <p className="prov-note">{readFailed ? UNCONFIRMED
      : 'A new decision is available. Review it separately. Your previous answer does not carry over.'}</p>
  </SidePanel>;
}

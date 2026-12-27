interface SaveActionsProps {
  /** What the save button says while no save runs. */
  label: string;
  busy: boolean;
  /** The form cannot be sent as it is. */
  blocked: boolean;
  onSave: () => void;
  onClose: () => void;
}

/** The footer of a side panel that saves a form. */
export default function SaveActions({ label, busy, blocked, onSave, onClose }: SaveActionsProps) {
  return (
    <>
      <button type="button" className="btn" disabled={busy || blocked} onClick={onSave}>{busy ? 'Saving…' : label}</button>
      <button type="button" className="btn-ghost" onClick={onClose} disabled={busy}>Cancel</button>
    </>
  );
}

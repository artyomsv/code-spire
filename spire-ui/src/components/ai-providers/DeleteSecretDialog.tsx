import ConfirmDialog from '../ConfirmDialog';

interface DeleteSecretDialogProps {
  label: string;
  /** What is lost for good, said before the operator confirms. */
  warning: string;
  onDelete: () => Promise<void>;
  onClose: () => void;
}

/**
 * Asks before a switched-off key or seat is deleted: its stored secret is erased for good. A refusal is said above the
 * table, where every other action of a row says what happened.
 */
export default function DeleteSecretDialog({ label, warning, onDelete, onClose }: DeleteSecretDialogProps) {
  return (
    <ConfirmDialog title={`Delete “${label}”?`} danger confirmLabel="Delete" busyLabel="Deleting…"
      message={`This cannot be undone. ${warning}`} onConfirm={onDelete} onClose={onClose} />
  );
}

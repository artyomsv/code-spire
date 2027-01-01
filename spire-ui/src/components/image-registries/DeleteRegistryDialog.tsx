import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import DeleteSecretDialog from '../ai-providers/DeleteSecretDialog';
import { readRegistriesAgain, RegistryRefusedError, type ImageRegistry } from './imageRegistriesApi';
import { changedBeforeDelete, nameOf, NOT_DELETED } from './registryWords';

interface DeleteRegistryDialogProps {
  /** The registry as the list showed it when Delete was pressed. */
  opened: ImageRegistry;
  /** Whether it is the selected one now: another change can have moved the selection since the dialog opened. */
  isSelected: boolean;
  onDelete: (shown: ImageRegistry) => Promise<void>;
  onClose: () => void;
}

function deleteWarning(isSelected: boolean): string {
  const kept = 'The saved login is erased. Images that are in the registry stay there.';
  return isSelected ? `${kept} This registry is the selected one, so no place for images is left then.` : kept;
}

/**
 * Asks before a registry is deleted, and sends the revision of what it shows, never a newer one of the list. When somebody
 * else changed the registry meanwhile, it stays open and says what the registry is now: a second Delete is about that.
 */
export default function DeleteRegistryDialog({ opened, isSelected, onDelete, onClose }: DeleteRegistryDialogProps) {
  const client = useQueryClient();
  const [shown, setShown] = useState(opened);

  /** The same registry as it is now. */
  async function present(): Promise<ImageRegistry> {
    const rows = await readRegistriesAgain(client).catch((unread: Error) => {
      throw new Error(`${NOT_DELETED} ${unread.message}`);
    });
    const current = rows.find(row => row.id === shown.id);
    if (!current) throw new RegistryRefusedError('registry_unknown');
    return current;
  }

  async function confirm() {
    try {
      await onDelete(shown);
    } catch (failure) {
      if (!(failure instanceof RegistryRefusedError) || failure.reason !== 'registry_changed') throw failure;
      const current = await present();
      setShown(current);
      throw new Error(changedBeforeDelete(current));
    }
  }

  return (
    <DeleteSecretDialog label={nameOf(shown)} warning={deleteWarning(isSelected)} onDelete={confirm} onClose={onClose} />
  );
}

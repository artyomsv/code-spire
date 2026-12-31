import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { invalidateLive } from '../../liveCache';
import type { Outcome } from '../ai-providers/useActionRunner';
import { deleteImageRegistry, imageRegistriesKey, RegistryRefusedError, selectImageRegistry, type ImageRegistry } from './imageRegistriesApi';
import { nameOf } from './registryWords';
import { useFocusAfterWork } from './useFocusAfterWork';
import type { FormTask } from './useRegistryForm';

/** One thing at a time, until the list that shows it was read. */
export interface PageTask {
  kind: FormTask | 'select';
  id?: string;
}

interface RegistryActionsOptions {
  isBusy: boolean;
  onTask: (task: PageTask | null) => void;
  /** The registry with this id is gone, so nothing may go on with it. */
  onDeleted: (id: string) => void;
  onSaved: () => void;
}

/**
 * The changes of the list. Each one reads the list again and never shows the answer of the change itself: that answer can
 * come late, after the person left the page, came back and changed something else.
 */
export function useRegistryActions({ isBusy, onTask, onDeleted, onSaved }: RegistryActionsOptions) {
  const client = useQueryClient();
  const focusLater = useFocusAfterWork(isBusy);
  const [outcome, setOutcome] = useState<Outcome | null>(null);
  const readAgain = () => invalidateLive(client, imageRegistriesKey);

  /** A registry that is gone was deleted by somebody else, so the list on this page is old. */
  function noteGone(failure: unknown) {
    if (failure instanceof RegistryRefusedError && failure.reason === 'registry_unknown') void readAgain();
  }

  async function select(row: ImageRegistry, pressed: HTMLElement, edit: HTMLElement | null) {
    onTask({ kind: 'select', id: row.id });
    setOutcome(null);
    try {
      await selectImageRegistry(row.id);
      await readAgain();
      setOutcome({ text: `${nameOf(row)} is selected.` });
      // The pressed button can still be on the page for a moment, because the new list is drawn a little later. When that
      // list could not be read, the pressed button stays, and Edit is disabled and takes no focus.
      focusLater(pressed, client.getQueryState(imageRegistriesKey)?.error ? pressed : edit);
    } catch (failure) {
      focusLater(pressed, pressed);
      noteGone(failure);
      setOutcome({ text: failure instanceof Error ? failure.message : String(failure), bad: true });
    } finally {
      onTask(null);
    }
  }

  /** @param shown the registry as the person saw it, with the revision of that moment */
  async function remove(shown: ImageRegistry) {
    setOutcome(null);
    try {
      await deleteImageRegistry(shown.id, shown.revision);
    } catch (failure) {
      noteGone(failure);
      throw failure;
    }
    await readAgain();
    setOutcome({ text: `${nameOf(shown)} is deleted.` });
    onDeleted(shown.id);
  }

  async function saved() {
    await readAgain();
    setOutcome({ text: 'The registry is saved.' });
    onSaved();
  }

  return { outcome, forget: () => setOutcome(null), select, remove, saved };
}

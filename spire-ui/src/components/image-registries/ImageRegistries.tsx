import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Container } from 'lucide-react';
import { invalidateLive, writeLive } from '../../liveCache';
import ActionOutcome from '../ai-providers/ActionOutcome';
import DeleteSecretDialog from '../ai-providers/DeleteSecretDialog';
import ReadError from '../ai-providers/ReadError';
import type { Outcome } from '../ai-providers/useActionRunner';
import {
  deleteImageRegistry, imageRegistriesKey, listImageRegistries, RegistryRefusedError, selectImageRegistry, type ImageRegistry,
} from './imageRegistriesApi';
import RegistriesTable from './RegistriesTable';
import RegistryForm from './RegistryForm';
import { nameOf } from './registryWords';
import { useFocusAfterWork } from './useFocusAfterWork';
import type { FormTask } from './useRegistryForm';

/** One thing at a time: every answer is the whole list, so an older one must not replace a newer one. */
interface PageTask {
  kind: FormTask | 'select';
  id?: string;
}

function useRegistriesRead() {
  const read = useQuery({ queryKey: imageRegistriesKey, queryFn: () => listImageRegistries() });
  return {
    rows: read.data,
    error: read.error,
    // A cached list is shown at once but may be out of date, so an edit or a delete waits for this visit's read.
    isCurrent: read.isFetchedAfterMount && read.isSuccess,
  };
}

/** The form below the list, and where the keyboard goes back to when an edit ends. */
function useEditing(isBusy: boolean) {
  const [editing, setEditing] = useState<ImageRegistry | null>(null);
  /** A new number is a new, empty form. */
  const [round, setRound] = useState(0);
  const opener = useRef<HTMLElement | null>(null);
  useEffect(() => {
    // A button that is disabled takes no focus, so this waits for the end of the work.
    if (editing || isBusy) return;
    opener.current?.focus();
    opener.current = null;
  }, [editing, isBusy]);
  return {
    editing,
    formKey: `${editing?.id ?? 'new'}-${round}`,
    open: (row: ImageRegistry, from: HTMLElement) => {
      opener.current = from;
      setEditing(row);
      setRound(current => current + 1);
    },
    close: () => {
      setEditing(null);
      setRound(current => current + 1);
    },
  };
}

function useRegistryActions(editing: ReturnType<typeof useEditing>, isBusy: boolean, onTask: (task: PageTask | null) => void) {
  const client = useQueryClient();
  const focusLater = useFocusAfterWork(isBusy);
  const [outcome, setOutcome] = useState<Outcome | null>(null);

  function show(rows: ImageRegistry[], text: string) {
    writeLive(client, imageRegistriesKey, rows);
    setOutcome({ text });
  }

  /** A registry that is gone was deleted by somebody else, so the list on this page is old. */
  function noteGone(failure: unknown) {
    if (failure instanceof RegistryRefusedError && failure.reason === 'registry_unknown') void invalidateLive(client, imageRegistriesKey);
  }

  async function select(row: ImageRegistry, pressed: HTMLElement, edit: HTMLElement | null) {
    onTask({ kind: 'select', id: row.id });
    setOutcome(null);
    try {
      show(await selectImageRegistry(row.id), `${nameOf(row)} is selected.`);
      // The pressed button can still be on the page for a moment, because the new list is drawn a little later.
      focusLater(pressed, edit);
    } catch (failure) {
      focusLater(pressed, pressed);
      noteGone(failure);
      setOutcome({ text: failure instanceof Error ? failure.message : String(failure), bad: true });
    } finally {
      onTask(null);
    }
  }

  async function remove(row: ImageRegistry) {
    setOutcome(null);
    try {
      show(await deleteImageRegistry(row.id), `${nameOf(row)} is deleted.`);
      if (editing.editing?.id === row.id) editing.close();
    } catch (failure) {
      noteGone(failure);
      throw failure;
    }
  }

  return {
    outcome,
    forget: () => setOutcome(null),
    select,
    remove,
    saved: (rows: ImageRegistry[]) => {
      show(rows, 'The registry is saved.');
      editing.close();
    },
  };
}

/** What there is to say about the list itself: it failed, is old, is not read yet, is empty, or none is selected. */
function ListStatus({ rows, error, isCurrent }: ReturnType<typeof useRegistriesRead>) {
  const client = useQueryClient();
  return (
    <>
      {error && <ReadError what="the image registries" error={error} onRetry={() => void invalidateLive(client, imageRegistriesKey)} />}
      {!rows && !error && <p className="prov-note" role="status" aria-busy="true">Loading the image registries…</p>}
      {rows && rows.length > 0 && !isCurrent && !error && (
        <p className="prov-note" role="status">This is the last list that was read. Edit and Delete open when the new one is here.</p>
      )}
      {rows && rows.length > 0 && !rows.some(row => row.selected === true) && (
        <p className="prov-note">No registry is selected, so there is no place for images. Press Save images here on one of them.</p>
      )}
      {rows?.length === 0 && (
        <div className="wh-empty">
          <div className="wh-empty-icon"><Container size={22} aria-hidden="true" /></div>
          <div className="wh-empty-title">No image registry yet</div>
          <p className="wh-empty-text">Add one below. The first one is selected as the place for images.</p>
        </div>
      )}
    </>
  );
}

function deleteWarning(row: ImageRegistry): string {
  const kept = 'The saved login is erased. Images that are in the registry stay there.';
  return row.selected === true ? `${kept} This registry is the selected one, so no place for images is left then.` : kept;
}

/** Settings → Image registries: the logins of registries, and the one where the app saves the images that it makes. */
export default function ImageRegistries() {
  const read = useRegistriesRead();
  const { rows, isCurrent } = read;
  const [task, setTask] = useState<PageTask | null>(null);
  const editing = useEditing(task !== null);
  const actions = useRegistryActions(editing, task !== null, setTask);
  const [deleting, setDeleting] = useState<ImageRegistry | null>(null);
  // Another change can have moved the selection since the dialog opened.
  const toDelete = rows?.find(row => row.id === deleting?.id) ?? deleting;
  return (
    <section className="content">
      <div className="card">
        <div className="prov-head"><h2 className="prov-title">Image registries</h2></div>
        <p className="prov-note">
          The app saves the images that it makes for checks here. On Kubernetes one is needed. On Docker you can do without.
          No check uses these images yet.
        </p>
        <ActionOutcome outcome={actions.outcome} />
        <ListStatus {...read} />
        {rows && rows.length > 0 && (
          <RegistriesTable rows={rows} isBusy={task !== null} isCurrent={isCurrent}
            selectingId={task?.kind === 'select' ? task.id ?? null : null}
            onSelect={(row, pressed, edit) => void actions.select(row, pressed, edit)}
            onDelete={setDeleting}
            onEdit={(row, opener) => { actions.forget(); editing.open(row, opener); }} />
        )}
      </div>
      <RegistryForm key={editing.formKey} initial={editing.editing} isBusy={task !== null}
        task={task === null || task.kind === 'select' ? null : task.kind}
        onTask={kind => setTask(kind && { kind })} onSaved={actions.saved} onClose={editing.close} />
      {deleting && toDelete && (
        <DeleteSecretDialog label={nameOf(toDelete)} warning={deleteWarning(toDelete)}
          onDelete={() => actions.remove(deleting)} onClose={() => setDeleting(null)} />
      )}
    </section>
  );
}

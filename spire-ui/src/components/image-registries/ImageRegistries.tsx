import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Container } from 'lucide-react';
import { invalidateLive } from '../../liveCache';
import ActionOutcome from '../ai-providers/ActionOutcome';
import ReadError from '../ai-providers/ReadError';
import DeleteRegistryDialog from './DeleteRegistryDialog';
import { imageRegistriesKey, listImageRegistries, type ImageRegistry } from './imageRegistriesApi';
import RegistriesTable from './RegistriesTable';
import RegistryForm from './RegistryForm';
import { useRegistryActions, type PageTask } from './useRegistryActions';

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

/** Settings → Image registries: the logins of registries, and the one where the app saves the images that it makes. */
export default function ImageRegistries() {
  const read = useRegistriesRead();
  const { rows, isCurrent } = read;
  const [task, setTask] = useState<PageTask | null>(null);
  const editing = useEditing(task !== null);
  const actions = useRegistryActions({
    isBusy: task !== null,
    onTask: setTask,
    onDeleted: id => { if (editing.editing?.id === id) editing.close(); },
    onSaved: editing.close,
  });
  const [deleting, setDeleting] = useState<ImageRegistry | null>(null);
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
      <RegistryForm key={editing.formKey} initial={editing.editing} isBusy={task !== null && task.kind !== 'select'}
        task={task === null || task.kind === 'select' ? null : task.kind}
        onTask={kind => setTask(kind && { kind })} onSaved={actions.saved} onClose={editing.close} />
      {deleting && (
        <DeleteRegistryDialog opened={deleting} isSelected={(rows?.find(row => row.id === deleting.id) ?? deleting).selected === true}
          onDelete={shown => actions.remove(rows?.find(row => row.id === shown.id) ?? shown)} onClose={() => setDeleting(null)} />
      )}
    </section>
  );
}

import { useId, useLayoutEffect, useRef, useState } from 'react';
import ConfirmDialog from '../ConfirmDialog';
import { useMutation, useQuery } from '@tanstack/react-query';
import { ResumeForm, RestartFacts } from './ResumeForm';
import { resumePreview, resumeSuspended, type ResumeChoice, type ResumePreview } from './resumeApi';
import { workKeys } from './workQueries';

interface Props {
  id: string;
  revision: number;
  started: () => number;
  done: (number: number) => void;
  cancel: () => void;
}

export default function ResumeDialog({ id, revision, started, done, cancel }: Props) {
  const title = useId();
  const [choice, select] = useState<ResumeChoice | null>(null);
  const [confirmation, confirm] = useState<ResumePreview | null>(null);
  const [changed, setChanged] = useState(false);
  const active = useRef<symbol | null>(null);
  useLayoutEffect(() => {
    active.current = Symbol();
    return () => { active.current = null; };
  }, [id, revision]);
  const [note, write] = useState('');
  const query = useQuery({
    queryKey: workKeys.resume(id, revision), queryFn: () => resumePreview(id),
    retry: false, gcTime: 0, refetchOnMount: 'always', refetchOnWindowFocus: false, refetchOnReconnect: false,
  });
  const submit = useMutation({
    mutationFn: async (request: Parameters<typeof resumeSuspended>[1]) => {
      const number = started();
      await resumeSuspended(id, request);
      return number;
    },
    onSuccess: done,
    retry: false,
  });
  const preview = query.data;
  useLayoutEffect(() => {
    confirm(null);
    select(null);
  }, [id, revision, preview?.binding]);
  const busy = submit.isPending || submit.isSuccess;
  const stale = preview && preview.revision !== revision;
  const error = submit.error ?? query.error;
  const ready = preview !== undefined && !stale && !query.isFetching && !error;
  const option = preview?.choices.find(o => o.choice === choice && o.available);
  const allowed = ready && option;
  function resume() {
    if (!allowed || !preview || !choice || !note.trim() || busy) return;
    if (choice === 'CONTINUE')
      submit.mutate({ expectedRevision: preview.revision, binding: preview.binding, choice, note: note.trim() });
    else confirm(preview);
  }
  function dismiss() {
    confirm(null);
    select(null);
  }
  async function restart() {
    if (!confirmation || !option || busy) return;
    const current = active.current;
    const fresh = await query.refetch();
    if (!current || current !== active.current) return;
    if (!fresh.data || fresh.error || fresh.data.binding !== confirmation.binding || fresh.data.revision !== revision
        || !fresh.data.choices.some(o => o.choice === option.choice && o.available)) {
      setChanged(true);
      dismiss();
      return;
    }
    submit.mutate({ expectedRevision: revision, binding: confirmation.binding, choice: option.choice, note: note.trim() });
  }
  function refresh() {
    dismiss();
    setChanged(false);
    submit.reset();
    void query.refetch();
  }
  if (confirmation && option && confirmation.binding === preview?.binding && !stale && !error) {
    return <ConfirmDialog title={option.label} danger confirmLabel="Confirm restart" busyLabel="Rechecking…"
      onClose={dismiss} onConfirm={restart} message={<RestartFacts preview={confirmation} option={option} note={note} />} />;
  }
  return <ResumeForm write={write} resume={resume} refresh={refresh} cancel={cancel}
    select={value => { setChanged(false); select(value); }}
    state={{ title, preview: ready ? preview : undefined, checking: query.isFetching, error, changed, stale: stale === true, busy, choice, option, note }} />;
}

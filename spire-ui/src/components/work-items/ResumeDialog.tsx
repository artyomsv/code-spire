import { useId, useLayoutEffect, useRef, useState } from 'react';
import ConfirmDialog from '../ConfirmDialog';
import { useMutation, useQuery } from '@tanstack/react-query';
import { X } from 'lucide-react';
import { useMediaQuery } from '../../hooks/useMediaQuery';
import { ResumeList, ResumeTable } from './ResumeChoices';
import { Effects, ResumeDetails, ResumeNotice, ResumeNotices, ResumeStatus } from './ResumeFacts';
import { resumePreview, resumeSuspended, type ResumeChoice, type ResumeOption, type ResumePreview } from './resumeApi';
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
  const wide = useMediaQuery('(min-width: 900px)');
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
      onClose={dismiss} onConfirm={restart} message={<div className="resume-confirm">
        <ResumeStatus preview={confirmation} />
        <Effects option={option} preview={confirmation} />
        <p><strong>Your reason: </strong>{note.trim()}</p>
        <ResumeDetails preview={confirmation} option={option} />
      </div>} />;
  }
  const noteField = <label className="field resume-note"><strong>Why are you resuming it?</strong>
    <textarea required rows={2} disabled={busy} value={note} placeholder="For example: I fixed the reviewer account."
      onChange={e => write(e.target.value)} /></label>;
  const choices = { name: title, busy, choice, select: (value: ResumeChoice) => { setChanged(false); select(value); } };
  // A server from before the short facts gives nothing to compare, so its sentences go into the list.
  const compare = wide && preview?.choices.every(o => o.effects);
  return <div className="modal-overlay">
    <div className={compare ? 'modal tall resume resume-wide' : 'modal tall resume'} role="dialog" aria-modal="true" aria-labelledby={title}>
      <div className="modal-head resume-title">
        <div><h3 id={title}>Resume this work item</h3>{ready && <ResumeStatus preview={preview} />}</div>
        <button type="button" className="iconbtn" aria-label="Close" disabled={busy} onClick={cancel}><X size={16} aria-hidden="true" /></button>
      </div>
      <div className="modal-body">
        {query.isFetching && <p role="status">Checking the ticket, policy and branch heads…</p>}
        {error && <ResumeNotice tone="error" alert>{error.message} Refresh the preview before trying again.</ResumeNotice>}
        {changed && !error && !stale && <ResumeNotice tone="warn" alert>The evidence changed. Review the new preview and select again.</ResumeNotice>}
        {stale && <ResumeNotice tone="warn" alert>The work item changed. Close this dialog and reopen it from the latest revision.</ResumeNotice>}
        {ready && <>
          <ResumeNotices preview={preview} />
          {compare ? <><ResumeTable preview={preview} {...choices} />{noteField}</>
            : <ResumeList preview={preview} {...choices}>{noteField}</ResumeList>}
          <ResumeDetails preview={preview} />
        </>}
      </div>
      <div className="resume-foot">
        <span role="status">{ready ? hint(option, note) : ''}</span>
        <button type="button" className="btn-ghost" disabled={busy} onClick={cancel}>Cancel</button>
        {error ? <button type="button" className="btn" disabled={query.isFetching} onClick={refresh}>Refresh preview</button>
          : <button type="button" className={option && option.choice !== 'CONTINUE' ? 'btn btn-danger' : 'btn'}
            disabled={!allowed || !note.trim() || busy} onClick={resume}>{busy ? 'Resuming…' : option?.label ?? 'Resume'}</button>}
      </div>
    </div>
  </div>;
}

/** The one thing that is still missing before the main button works. */
function hint(option: ResumeOption | undefined, note: string) {
  if (!option) return 'Select an option.';
  if (!note.trim()) return 'Write a reason to go on.';
  return option.choice === 'CONTINUE' ? '' : 'You will confirm this once more.';
}

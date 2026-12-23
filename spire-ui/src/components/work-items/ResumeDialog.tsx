import { useId, useLayoutEffect, useRef, useState } from 'react';
import ConfirmDialog from '../ConfirmDialog';
import { useMutation, useQuery } from '@tanstack/react-query';
import { resumePreview, resumeSuspended, type ResumePreview, type ResumeChoice } from './resumeApi';
import { workKeys } from './workQueries';
import { workReason } from './workReasons';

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
      onClose={dismiss} onConfirm={restart} message={<div style={{ overflowWrap: 'anywhere' }}>
        <Summary preview={confirmation} />
        <p>Generation {option.generation} · {option.consequence}</p>
        <p>Target {option.startHead}</p>
        <Cost builds={option.builds} />
        <p>Resume note · {note.trim()}</p>
      </div>} />;
  }
  return <div className="modal-overlay">
    <div className="modal tall" role="dialog" aria-modal="true" aria-labelledby={title}>
      <div className="modal-head"><h3 id={title}>Recheck and resume</h3></div>
      <div className="modal-body">
        {query.isFetching && <p role="status">Checking the ticket, policy and branch heads…</p>}
        {error && <p role="alert" className="prov-error">{error.message} Refresh the preview before trying again.</p>}
        {changed && !error && !stale && <p role="alert">The evidence changed. Review the new preview and select again.</p>}
        {stale && <p role="alert">The work item changed. Close this dialog and reopen it from the latest revision.</p>}
        {ready && <>
          <Summary preview={preview} />
          <Options preview={preview} title={title} busy={busy} choice={choice} select={value => { setChanged(false); select(value); }} />
          <label>Resume note (required)
            <textarea aria-label="Resume note" required disabled={busy} value={note} onChange={e => write(e.target.value)} />
          </label>
        </>}
        <div className="modal-actions">
          <button type="button" className="btn-ghost" disabled={busy} onClick={cancel}>Cancel</button>
          {error && <button type="button" className="btn" disabled={query.isFetching} onClick={refresh}>Refresh preview</button>}
          {!error && <button type="button" className="btn" disabled={!allowed || !note.trim() || busy}
            onClick={resume}>{busy ? 'Resuming…' : 'Resume work'}</button>}
        </div>
      </div>
    </div>
  </div>;
}

function Summary({ preview }: { preview: ResumePreview }) {
  return <>
    <div>
      <strong>Suspended during {preview.phase} · Generation {preview.generation}</strong>
      <p>Build runs spent {preview.runs.spent} of {preview.runs.maxRunsPerItem} · {preview.runs.remaining} remaining</p>
      <p className="prov-sub">{preview.costNote}</p>
    </div>
    <div style={{ overflowWrap: 'anywhere' }}>
      {preview.targets.pullRequest && <p>Pull request #{preview.targets.pullRequest.number} · {preview.targets.pullRequest.url}</p>}
      {preview.reservedRestart && <p role="status">
        Reserved restart · {preview.choices.find(o => o.choice === preview.reservedRestart)?.label}.{' '}
        {preview.closeState === 'closed'
          ? 'Closure confirmed. Confirm the reserved choice to finish without another close.'
          : preview.closeState === 'uncertain'
            ? 'Closure is unconfirmed. Wait for the original command to end. Verify the factory author, number, branches and head before closing it manually without deleting the branch. Reopen this preview to reconcile.'
            : 'The original target or merge state could not be verified. Leave the request untouched and investigate before retrying.'}
      </p>}
      {preview.targets.pullRequest && <p>Pull request target · {preview.targets.preparedBase.name}</p>}
      {preview.retry && <p>Prepared base {preview.targets.preparedBase.name} at {preview.targets.preparedCommit}
        {' · '}Current tip {preview.targets.preparedBase.head ?? 'unavailable'}</p>}
      {!preview.retry && <p>Work branch {preview.targets.workBranch.name ?? 'unassigned'} · {preview.targets.workBranch.head ?? 'no verified head'}</p>}
      {preview.targets.recordedHead && preview.targets.recordedHead !== preview.targets.workBranch.head &&
        <p>Previously delivered at {preview.targets.recordedHead}</p>}
      <p>Configured base {preview.targets.configuredBase.name ?? 'unset'} · {preview.targets.configuredBase.head ?? 'head unavailable'}</p>
    </div>
  </>;
}

function Cost({ builds }: { builds: ResumePreview['choices'][number]['builds'] }) {
  return <p>Builds now {builds.immediate} · {builds.minimum == null ? 'Total unknown until planning' : `Minimum total ${builds.minimum}`}
    {builds.shortfall && ' · Insufficient runs'}</p>;
}

interface OptionsProps {
  preview: ResumePreview;
  title: string;
  busy: boolean;
  choice: ResumeChoice | null;
  select: (choice: ResumeChoice) => void;
}

function refusalText(choice: ResumeChoice, reason: string) {
  if (choice === 'BACK_TO_PLAN') {
    if (reason === 'artifacts_changed') return 'The stored specification or plan no longer matches the approved content. Reuse is blocked.';
    if (reason === 'artifacts_unavailable') return 'The approved texts could not be read. Check artifact storage before trying again.';
  }
  return workReason(reason).replace(/_/g, ' ');
}

function Options({ preview, title, busy, choice, select }: OptionsProps) {
  return <>
    {preview.choices.map(option => <div key={option.choice} style={{ overflowWrap: 'anywhere' }}>
      <label className="field-check">
        <input type="radio" name={title} checked={choice === option.choice}
          disabled={busy || !option.available} onChange={() => select(option.choice)} />
        <strong>{option.label}</strong>
      </label>
      <p>Generation {option.generation} · {option.consequence}</p>
      {option.choice === 'CONTINUE' && preview.phase === 'land' && <p>
        Approve the new decision on the dashboard or with its tracker command, even under automatic policy.
        Review and checks must pass on the displayed head. A human push requires fresh review and passing
        forge checks. An earlier approval cannot authorize this merge.
      </p>}
      {option.choice === 'CONTINUE' && preview.retry && preview.retry.step <= preview.retry.total &&
        <p>Retry step {preview.retry.step} of {preview.retry.total}.{' '}
          {preview.retry.refusal ? 'No safe starting point confirmed.'
            : preview.retry.checkpointRun ? `Reuse parked checkpoint ${preview.retry.checkpointRun}.`
              : 'Start from the prepared base. No checkpoint is needed.'}</p>}
      <p className="prov-sub">Target {option.startHead ?? 'unavailable'}</p>
      <Cost builds={option.builds} />
      {!option.available && <p className="prov-error">Unavailable. {option.refusals.map(reason => refusalText(option.choice, reason)).join(' ')}</p>}
    </div>)}
  </>;
}

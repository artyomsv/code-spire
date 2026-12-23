import { useId, useState } from 'react';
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
  const busy = submit.isPending || submit.isSuccess;
  const stale = preview && preview.revision !== revision;
  const error = submit.error ?? query.error;
  const ready = preview !== undefined && !stale && !query.isFetching && !error;
  // Restarts will need a separate destructive confirmation.
  const allowed = ready && choice === 'CONTINUE' && preview.choices.some(o => o.choice === choice && o.available);
  function resume() {
    if (allowed && preview && choice && note.trim() && !busy)
      submit.mutate({ expectedRevision: preview.revision, binding: preview.binding, choice, note: note.trim() });
  }
  function refresh() {
    select(null);
    submit.reset();
    void query.refetch();
  }
  return <div className="modal-overlay">
    <div className="modal tall" role="dialog" aria-modal="true" aria-labelledby={title}>
      <div className="modal-head"><h3 id={title}>Recheck and resume</h3></div>
      <div className="modal-body">
        {query.isFetching && <p role="status">Checking the ticket, policy and branch heads…</p>}
        {error && <p role="alert" className="prov-error">{error.message} Refresh the preview before trying again.</p>}
        {stale && <p role="alert">The work item changed. Close this dialog and reopen it from the latest revision.</p>}
        {ready && <>
          <Summary preview={preview} />
          <Options preview={preview} title={title} busy={busy} choice={choice} select={select} />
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
      {preview.retry && <p>Prepared base {preview.targets.preparedBase.name} at {preview.targets.preparedCommit}
        {' · '}Current tip {preview.targets.preparedBase.head ?? 'unavailable'}</p>}
      {!preview.retry && <p>Work branch {preview.targets.workBranch.name ?? 'unassigned'} · {preview.targets.workBranch.head ?? 'no verified head'}</p>}
      {preview.targets.recordedHead && preview.targets.recordedHead !== preview.targets.workBranch.head &&
        <p>Previously delivered at {preview.targets.recordedHead}</p>}
      <p>Configured base {preview.targets.configuredBase.name ?? 'unset'} · {preview.targets.configuredBase.head ?? 'head unavailable'}</p>
    </div>
  </>;
}

interface OptionsProps {
  preview: ResumePreview;
  title: string;
  busy: boolean;
  choice: ResumeChoice | null;
  select: (choice: ResumeChoice) => void;
}

function Options({ preview, title, busy, choice, select }: OptionsProps) {
  return <>
    {preview.choices.map(option => <div key={option.choice} style={{ overflowWrap: 'anywhere' }}>
      <label className="field-check">
        <input type="radio" name={title} checked={choice === option.choice}
          disabled={busy || !option.available || option.choice !== 'CONTINUE'} onChange={() => select(option.choice)} />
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
      <p>Builds now {option.builds.immediate} · {option.builds.minimum == null ? 'Total unknown until planning' : `Minimum total ${option.builds.minimum}`}
        {option.builds.shortfall && ' · Insufficient runs'}</p>
      {!option.available && <p className="prov-error">Unavailable. {option.refusals.map(reason => workReason(reason).replace(/_/g, ' ')).join(' ')}</p>}
    </div>)}
  </>;
}

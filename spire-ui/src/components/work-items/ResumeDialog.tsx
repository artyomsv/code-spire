import { useId, useState } from 'react';
import ConfirmDialog from '../ConfirmDialog';
import { ResumeForm, RestartFacts } from './ResumeForm';
import { useConfirmedRestart, useResumeCalls, useResumeSelection, type ResumeTarget } from './useResume';

export default function ResumeDialog({ cancel, ...target }: ResumeTarget & { cancel: () => void }) {
  const title = useId();
  const [note, write] = useState('');
  const calls = useResumeCalls(target);
  const { query, submit, preview, stale, error, busy, ready } = calls;
  const selection = useResumeSelection(target, preview?.binding);
  const { choice, confirmation, changed, dismiss, select } = selection;
  const restart = useConfirmedRestart(target, calls, selection);
  const option = preview?.choices.find(o => o.choice === choice && o.available);
  function resume() {
    if (!ready || !preview || !option || !note.trim() || busy) return;
    if (option.choice !== 'CONTINUE') selection.confirm(preview);
    else submit.mutate({ expectedRevision: preview.revision, binding: preview.binding, choice: option.choice, note: note.trim() });
  }
  function refresh() {
    dismiss();
    selection.setChanged(false);
    submit.reset();
    void query.refetch();
  }
  if (confirmation && option && confirmation.binding === preview?.binding && !stale && !error)
    return <ConfirmDialog title={option.label} danger confirmLabel="Confirm restart" busyLabel="Rechecking…" onClose={dismiss}
      onConfirm={() => restart(option.choice, note.trim())} message={<RestartFacts preview={confirmation} option={option} note={note} />} />;
  return <ResumeForm {...{ write, resume, refresh, cancel, select }}
    state={{ title, preview: ready ? preview : undefined, checking: query.isFetching, error, changed, stale, busy, choice, option, note }} />;
}

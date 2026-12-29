import { X } from 'lucide-react';
import { useMediaQuery } from '../../hooks/useMediaQuery';
import { ResumeList, ResumeTable } from './ResumeChoices';
import { Effects, ReservedNotice, ResumeDetails, ResumeNotice, ResumeNotices, ResumeStatus } from './ResumeFacts';
import type { ResumeChoice, ResumeOption, ResumePreview } from './resumeApi';

export interface ResumeFormState {
  title: string;
  /** The preview a person may act on; absent while it is read, after an error and when it is stale. */
  preview: ResumePreview | undefined;
  checking: boolean;
  error: Error | null;
  changed: boolean;
  stale: boolean;
  busy: boolean;
  choice: ResumeChoice | null;
  option: ResumeOption | undefined;
  note: string;
}

interface Props {
  state: ResumeFormState;
  select: (choice: ResumeChoice) => void;
  write: (note: string) => void;
  resume: () => void;
  refresh: () => void;
  cancel: () => void;
}

/** The question itself: the options, the note and the button that starts the selected one. */
export function ResumeForm(props: Props) {
  const { state, cancel } = props;
  const wide = useMediaQuery('(min-width: 900px)');
  // A server from before the short facts gives nothing to compare, so its sentences go into the list.
  const compare = wide && state.preview?.choices.every(option => option.effects) === true;
  return <div className="modal-overlay">
    <div className={compare ? 'modal tall resume resume-wide' : 'modal tall resume'} role="dialog" aria-modal="true" aria-labelledby={state.title}>
      <div className="modal-head resume-title">
        <div><h3 id={state.title}>Resume this work item</h3>{state.preview && <ResumeStatus preview={state.preview} />}</div>
        <button type="button" className="iconbtn" aria-label="Close" disabled={state.busy} onClick={cancel}><X size={16} aria-hidden="true" /></button>
      </div>
      <div className="modal-body">
        <Alerts state={state} />
        {state.preview && <Question {...props} preview={state.preview} layout={compare ? 'table' : 'list'} />}
      </div>
      <Footer {...props} />
    </div>
  </div>;
}

function Alerts({ state: { checking, error, changed, stale } }: Pick<Props, 'state'>) {
  return <>
    {checking && <p role="status">Checking the ticket, policy and branch heads…</p>}
    {error && <ResumeNotice tone="error" alert>{error.message} Refresh the preview before trying again.</ResumeNotice>}
    {changed && !error && !stale && <ResumeNotice tone="warn" alert>The evidence changed. Review the new preview and select again.</ResumeNotice>}
    {stale && <ResumeNotice tone="warn" alert>The work item changed. Close this dialog and reopen it from the latest revision.</ResumeNotice>}
  </>;
}

function Question({ state, select, write, preview, layout }: Props & { preview: ResumePreview; layout: 'table' | 'list' }) {
  const note = <label className="field resume-note"><strong>Why are you resuming it?</strong>
    <textarea required rows={2} disabled={state.busy} value={state.note} placeholder="For example: I fixed the reviewer account."
      onChange={e => write(e.target.value)} /></label>;
  const choices = { preview, name: state.title, busy: state.busy, choice: state.choice, select };
  return <>
    <ResumeNotices preview={preview} />
    {layout === 'table' ? <><ResumeTable {...choices} />{note}</> : <ResumeList {...choices}>{note}</ResumeList>}
    <ResumeDetails preview={preview} />
  </>;
}

function Footer({ state, resume, refresh, cancel }: Props) {
  const { option, busy } = state;
  return <div className="resume-foot">
    <span role="status">{hint(state)}</span>
    <button type="button" className="btn-ghost" disabled={busy} onClick={cancel}>Cancel</button>
    {state.error ? <button type="button" className="btn" disabled={state.checking} onClick={refresh}>Refresh preview</button>
      : <button type="button" className={option && option.choice !== 'CONTINUE' ? 'btn btn-danger' : 'btn'}
        disabled={!state.preview || !option || !state.note.trim() || busy} onClick={resume}>{busy ? 'Resuming…' : option?.label ?? 'Resume'}</button>}
  </div>;
}

/** The one thing that is still missing before the main button works. */
function hint({ preview, option, note }: ResumeFormState) {
  if (!preview) return '';
  if (!preview.choices.some(o => o.available)) return 'No option is available now. Each option says why.';
  if (!option) return 'Select an option.';
  if (!note.trim()) return 'Write a reason to go on.';
  return option.choice === 'CONTINUE' ? '' : 'You will confirm this once more.';
}

/** What a person reads before a restart, which cannot be undone. */
export function RestartFacts({ preview, option, note }: { preview: ResumePreview; option: ResumeOption; note: string }) {
  return <div className="resume-confirm">
    <ResumeStatus preview={preview} />
    <ReservedNotice preview={preview} />
    <Effects option={option} preview={preview} />
    <p><strong>Your reason: </strong>{note.trim()}</p>
    <ResumeDetails preview={preview} option={option} />
  </div>;
}

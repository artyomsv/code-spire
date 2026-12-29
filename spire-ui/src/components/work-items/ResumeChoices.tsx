import type { ReactNode } from 'react';
import { Lock } from 'lucide-react';
import { buildsText, Effect, Effects, ResumeNotice } from './ResumeFacts';
import type { ResumeChoice, ResumeEffect, ResumeOption, ResumePreview } from './resumeApi';
import { workReason } from './workReasons';

interface Props {
  preview: ResumePreview;
  name: string;
  busy: boolean;
  choice: ResumeChoice | null;
  select: (choice: ResumeChoice) => void;
}

const SUMMARIES: Record<ResumeChoice, string> = {
  CONTINUE: 'Pick up where it stopped',
  BACK_TO_PLAN: 'Keep the plan, build it again',
  START_OVER: 'Write a new plan from the ticket',
};

const ROWS: { aspect: ResumeEffect['aspect']; label: string }[] = [
  { aspect: 'PLAN', label: 'Specification and plan' },
  { aspect: 'STEPS', label: 'Finished steps' },
  { aspect: 'PULL_REQUEST', label: 'Pull request' },
  { aspect: 'NEXT', label: 'What comes next' },
];

function refusalText(choice: ResumeChoice, reason: string) {
  if (choice === 'BACK_TO_PLAN') {
    if (reason === 'artifacts_changed') return 'The stored specification or plan no longer matches the approved content. Reuse is blocked.';
    if (reason === 'artifacts_unavailable') return 'The approved texts could not be read. Check artifact storage before trying again.';
  }
  return workReason(reason).replace(/_/g, ' ');
}

function refusals(option: ResumeOption) {
  return option.refusals.map(reason => refusalText(option.choice, reason)).join(' ');
}

function Head({ option, name, busy, choice, select }: Omit<Props, 'preview'> & { option: ResumeOption }) {
  const id = `${name}-${option.choice}`;
  return <label className="resume-head">
    <input type="radio" name={name} checked={choice === option.choice} disabled={busy || !option.available}
      aria-labelledby={id} aria-describedby={`${id}-summary`} onChange={() => select(option.choice)} />
    <span>
      <strong id={id}>{option.label}</strong>
      <span id={`${id}-summary`} className="resume-summary">
        {SUMMARIES[option.choice]}
        {!option.available && <span className="resume-locked"><Lock size={14} aria-hidden="true" />Not available now</span>}
      </span>
    </span>
  </label>;
}

function picked(option: ResumeOption, choice: ResumeChoice | null) {
  return option.choice === choice ? 'is-picked' : undefined;
}

function Row({ preview, choice, label, fact }: Props & { label: string; fact: (option: ResumeOption) => ReactNode }) {
  return <tr>
    <th scope="row">{label}</th>
    {preview.choices.map(option => <td key={option.choice} className={picked(option, choice)}>{fact(option)}</td>)}
  </tr>;
}

/** The wide layout: the options side by side, so that a person can compare them. */
export function ResumeTable(props: Props) {
  const { preview, choice } = props;
  const blocked = preview.choices.filter(option => !option.available);
  return <>
    <div role="radiogroup" aria-label="How to resume">
      <table className="resume-table">
        <thead><tr>
          <td />
          {preview.choices.map(option => <th key={option.choice} scope="col" className={picked(option, choice)}><Head {...props} option={option} /></th>)}
        </tr></thead>
        <tbody>
          {ROWS.map(row => <Row key={row.aspect} {...props} label={row.label} fact={option => {
            const effect = option.effects?.find(e => e.aspect === row.aspect);
            return effect ? <Effect effect={effect} /> : '—';
          }} />)}
          <Row {...props} label="Builds needed" fact={option => buildsText(option, preview)} />
        </tbody>
      </table>
    </div>
    {blocked.length > 0 && <ResumeNotice tone="locked">
      {blocked.map(option => <p key={option.choice}><strong>{option.label} is not available.</strong> {refusals(option)}</p>)}
    </ResumeNotice>}
  </>;
}

/** The narrow layout: one line for each option. The selected one opens and holds the note. */
export function ResumeList({ children, ...props }: Props & { children: ReactNode }) {
  const { preview, choice } = props;
  return <div role="radiogroup" aria-label="How to resume" className="resume-list">
    {preview.choices.map(option => <div key={option.choice} className={option.choice === choice ? 'resume-card is-picked' : 'resume-card'}>
      <Head {...props} option={option} />
      {!option.available && <div className="resume-reason">
        <p>{refusals(option)}</p>
        <details><summary>What it would do</summary><Effects option={option} preview={preview} /></details>
      </div>}
      {option.choice === choice && <div className="resume-open"><Effects option={option} preview={preview} />{children}</div>}
    </div>)}
  </div>;
}

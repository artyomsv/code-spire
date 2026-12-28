import { useId, useState, type KeyboardEvent } from 'react';
import type { PlanStep } from './workDraftApi';
import type { StepRow } from './workPreparationApi';
import StepSummaryView, { recordedNothing } from './StepSummaryView';
import StepText from './StepText';
import { shownState } from './StepRows';

const TABS = [
  { id: 'done', label: 'Done when' },
  { id: 'instructions', label: 'Instructions' },
  { id: 'result', label: 'Build result' },
] as const;
type TabId = typeof TABS[number]['id'];

function BuildResult({ row, state, problem }: { row: StepRow | undefined; state: string | null; problem: string | null }) {
  // A step that stopped while it was checked waits again, but its commit exists.
  if (!row || (row.state === 'waiting' && !row.head && !row.summary)) return <p className="factory-note">{problem ?? 'Nothing was built for this step yet.'}</p>;
  const isMissing = row.summaryState === 'summary_missing' || (row.summary !== null && recordedNothing(row.summary));
  return <>
    <p className="factory-note">{state}{row.head && <> · commit <code>{row.head.slice(0, 7)}</code></>}</p>
    {isMissing && <p className="factory-note">No decisions recorded</p>}
    {!isMissing && row.summary && <StepSummaryView summary={row.summary} />}
  </>;
}

interface DetailProps {
  step: PlanStep;
  number: number;
  row: StepRow | undefined;
  state: string | null;
  problem: string | null;
  /** The reader opened a text of this step, so a live update must not move them to another one. */
  keep: () => void;
}

/** One step in three tabs. The arrow keys move between them, as in every tab list. */
function StepDetail({ step, number, row, state, problem, keep }: DetailProps) {
  const id = useId();
  const [tab, setTab] = useState<TabId>('done');
  function choose(next: TabId) {
    setTab(next);
    keep();
  }
  function move(event: KeyboardEvent<HTMLDivElement>) {
    const by = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    if (by === 0) return;
    event.preventDefault();
    const next = TABS[(TABS.findIndex(entry => entry.id === tab) + by + TABS.length) % TABS.length].id;
    choose(next);
    document.getElementById(`${id}-${next}`)?.focus();
  }
  return <section className="plan-detail" aria-label={`Plan step ${number}`}>
    <h4>{number}. {step.title}</h4>
    <div className="panel-tabs" role="tablist" aria-label="Step texts" onKeyDown={move}>
      {TABS.map(entry => <button key={entry.id} id={`${id}-${entry.id}`} type="button" role="tab" aria-selected={entry.id === tab}
        aria-controls={`${id}-panel`} tabIndex={entry.id === tab ? 0 : -1} className={entry.id === tab ? 'panel-tab on' : 'panel-tab'}
        onClick={() => choose(entry.id)}>{entry.label}</button>)}
    </div>
    <div role="tabpanel" id={`${id}-panel`} aria-labelledby={`${id}-${tab}`}>
      {tab === 'done' && <StepText text={step.doneWhen} label={`Step ${number} done when`} />}
      {tab === 'instructions' && <StepText text={step.instruction} label={`Step ${number} instructions`} />}
      {tab === 'result' && <BuildResult row={row} state={state} problem={problem} />}
    </div>
  </section>;
}

interface Props {
  steps: PlanStep[];
  rows: StepRow[];
  /** Why the build results are not known; null when they are. */
  problem?: string | null;
  /** The item's work waits in the line for a build slot, so the step it stands at does not run. */
  isWaiting?: boolean;
}

/** The plan as a list with one step open beside it: the one that runs or failed, else the first, until a person picks another. */
export default function PlanSteps({ steps, rows, problem = null, isWaiting = false }: Props) {
  const [picked, setPicked] = useState<string | null>(null);
  const rowOf = (index: number) => rows.find(row => row.index === index);
  const current = steps.findIndex((_, index) => ['building', 'verifying', 'failed', 'refused'].includes(rowOf(index)?.state ?? ''));
  const chosen = steps.findIndex(step => step.id === picked);
  const open = chosen >= 0 ? chosen : Math.max(current, 0);
  const stateOf = (index: number) => {
    const row = rowOf(index);
    return row ? shownState(row.state, isWaiting) : null;
  };
  if (steps.length === 0) return null;
  return <div className="plan-steps">
    <ol aria-label="Plan steps">
      {steps.map((step, index) => <li key={step.id}>
        <button type="button" className="plan-pick" aria-current={index === open ? 'true' : undefined} onClick={() => setPicked(step.id)}>
          <span className="plan-n">{index + 1}</span><span className="plan-title">{step.title}</span>
          {stateOf(index) && <span className={`step-state ${stateOf(index)}`}>{stateOf(index)}</span>}
        </button>
      </li>)}
    </ol>
    <StepDetail key={steps[open].id} step={steps[open]} number={open + 1} row={rowOf(open)} state={stateOf(open)} problem={problem}
      keep={() => setPicked(steps[open].id)} />
  </div>;
}

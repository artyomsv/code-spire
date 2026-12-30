import { Check } from 'lucide-react';
import { useId, useState, type KeyboardEvent } from 'react';
import type { PlanStep } from './workDraftApi';
import type { StepRow } from './workPreparationApi';
import StepSummaryView, { recordedNothing } from './StepSummaryView';
import SoftPill from './SoftPill';
import StepText from './StepText';
import { shownState } from './StepRows';

const TABS = [
  { id: 'done', label: 'Done when' },
  { id: 'instructions', label: 'Instructions' },
  { id: 'result', label: 'Build result' },
] as const;
type TabId = typeof TABS[number]['id'];

interface ResultProps {
  row: StepRow | undefined;
  state: string | null;
  /** False while the build results are not read, so a missing row says nothing about the step. */
  isKnown: boolean;
}

function BuildResult({ row, state, isKnown }: ResultProps) {
  // A step that stopped while it was checked waits again, but its commit exists.
  if (!row || (row.state === 'waiting' && !row.head && !row.summaryState)) {
    return <p className="factory-note">{isKnown ? 'Nothing was built for this step yet.' : 'The build result is not known.'}</p>;
  }
  const isMissing = row.summaryState === 'summary_missing' || (row.summary !== null && recordedNothing(row.summary));
  return <>
    <p className="result-line">{state === 'passed' ? <SoftPill tone="good" icon={<Check size={12} aria-hidden="true" />}>Passed</SoftPill> : state}
      {row.head && <code>{row.head.slice(0, 7)}</code>}</p>
    {isMissing && <p className="factory-note">No decisions recorded</p>}
    {!isMissing && row.summary && <StepSummaryView summary={row.summary} />}
  </>;
}

interface DetailProps extends ResultProps {
  step: PlanStep;
  number: number;
  /** The reader opened a text of this step, so a live update must not move them to another one. */
  keep: () => void;
  isDecision: boolean;
}

interface TabsProps {
  id: string;
  tab: TabId;
  choose: (tab: TabId) => void;
}

/** The arrow keys move between the tabs, as in every tab list. */
function StepTabs({ id, tab, choose }: TabsProps) {
  function move(event: KeyboardEvent<HTMLDivElement>) {
    const by = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    if (by === 0) return;
    event.preventDefault();
    const next = TABS[(TABS.findIndex(entry => entry.id === tab) + by + TABS.length) % TABS.length].id;
    choose(next);
    document.getElementById(`${id}-${next}`)?.focus();
  }
  return <div className="panel-tabs" role="tablist" aria-label="Step texts" onKeyDown={move}>
    {TABS.map(entry => <button key={entry.id} id={`${id}-${entry.id}`} type="button" role="tab" aria-selected={entry.id === tab}
      aria-controls={`${id}-panel`} tabIndex={entry.id === tab ? 0 : -1} className={entry.id === tab ? 'panel-tab on' : 'panel-tab'}
      onClick={() => choose(entry.id)}>{entry.label}</button>)}
  </div>;
}

/** One step in three tabs. */
function StepDetail({ step, number, row, state, isKnown, keep, isDecision }: DetailProps) {
  const id = useId();
  const [tab, setTab] = useState<TabId>('done');
  function choose(next: TabId) {
    setTab(next);
    keep();
  }
  return <section className="plan-detail" aria-label={`Plan step ${number}`}>
    <h4>{step.title}</h4>
    <StepTabs id={id} tab={tab} choose={choose} />
    <div role="tabpanel" id={`${id}-panel`} aria-labelledby={`${id}-${tab}`} onClickCapture={keep}>
      {tab === 'done' && <StepText text={step.doneWhen} label={`Step ${number} done when`} isDecision={isDecision} proof={state === 'passed' ? 'passed' : 'open'} />}
      {tab === 'instructions' && <StepText text={step.instruction} label={`Step ${number} instructions`} isDecision={isDecision} />}
      {tab === 'result' && <BuildResult row={row} state={state} isKnown={isKnown} />}
    </div>
  </section>;
}

interface PickProps {
  number: number;
  title: string;
  state: string | null;
  isOpen: boolean;
  pick: () => void;
}

function StepPick({ number, title, state, isOpen, pick }: PickProps) {
  return <li><button type="button" className="plan-pick" aria-current={isOpen ? 'true' : undefined} onClick={pick}>
    <span className={state === 'passed' ? 'plan-n passed' : 'plan-n'}>{number}</span><span className="plan-title">{title}</span>
    {state && <span className={state === 'passed' ? 'sr-only' : `step-state ${state}`}>{state}</span>}
  </button></li>;
}

interface Props {
  steps: PlanStep[];
  rows: StepRow[];
  /** Why the build results are not known; null when they are. */
  problem?: string | null;
  /** The item's work waits in the line for a build slot, so the step it stands at does not run. */
  isWaiting?: boolean;
  /** The plan is being approved, so each text opens as it is stored. */
  isDecision?: boolean;
}

/** The plan as a list with one step open beside it: the one that runs or failed, else the first, until a person picks another. */
export default function PlanSteps({ steps, rows, problem = null, isWaiting = false, isDecision = false }: Props) {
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
  return <>
    {problem && <p className="factory-note">{problem}</p>}
    <div className="plan-steps">
      <ol aria-label="Plan steps">
        {steps.map((step, index) => <StepPick key={step.id} number={index + 1} title={step.title} state={stateOf(index)}
          isOpen={index === open} pick={() => setPicked(step.id)} />)}
      </ol>
      <StepDetail key={steps[open].id} step={steps[open]} number={open + 1} row={rowOf(open)} state={stateOf(open)}
        isKnown={problem === null} keep={() => setPicked(steps[open].id)} isDecision={isDecision} />
    </div>
  </>;
}

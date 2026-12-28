import { Check } from 'lucide-react';
import StepSummaryView, { recordedNothing } from './StepSummaryView';
import type { StepRow } from './workPreparationApi';

interface Props {
  rows: StepRow[];
  /** The item's work waits in the line for a build slot, so the step it stands at does not run. */
  isWaiting?: boolean;
}

/** The server names the current step by the item's phase alone; one that waits for a slot does not build or verify yet. */
export function shownState(state: StepRow['state'], isWaiting: boolean) {
  return isWaiting && (state === 'building' || state === 'verifying') ? 'queued' : state;
}

function Row({ row, isWaiting }: { row: StepRow; isWaiting: boolean }) {
  const state = shownState(row.state, isWaiting);
  const summary = row.summary && !recordedNothing(row.summary) ? row.summary : null;
  const isMissing = row.summaryState === 'summary_missing' || (row.summary !== null && summary === null);
  const line = <>
    {state === 'passed' ? <Check className="step-tick" size={15} aria-hidden="true" /> : <span className="step-tick" />}
    <span className="step-row-title">{row.index + 1}. {row.title}</span>
    {row.head && <code>{row.head.slice(0, 7)}</code>}
    <span className={state === 'passed' ? 'sr-only' : `step-state ${state}`}>{state}</span>
  </>;
  if (summary) return <li><details className="step-row"><summary>{line}</summary><StepSummaryView summary={summary} /></details></li>;
  return <li><div className="step-row">{line}</div>{isMissing && <p className="factory-note">No decisions recorded</p>}</li>;
}

/**
 * One row per plan step in the Build step (M4 slice 3, §6.10): its title, state, the commit it left, and what its agent
 * said it decided, expandable. A step whose run handed no summary says so plainly.
 */
export default function StepRows({ rows, isWaiting = false }: Props) {
  if (rows.length === 0) return null;
  return <ol className="step-rows" aria-label="Plan steps">
    {rows.map(row => <Row key={row.index} row={row} isWaiting={isWaiting} />)}
  </ol>;
}

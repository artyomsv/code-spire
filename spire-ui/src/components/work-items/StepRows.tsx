import { useState } from 'react';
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
  const [open, setOpen] = useState(false);
  const missing = row.summaryState === 'summary_missing' || (row.summary !== null && recordedNothing(row.summary));
  return <li className={`step-row ${state}`}>
    <span>{row.index + 1}. {row.title}</span> · <span className="step-state">{state}</span>
    {row.head && <> · <code>{row.head.slice(0, 7)}</code></>}
    {missing && <p className="factory-note">No decisions recorded</p>}
    {!missing && row.summary && <>
      {' '}<button type="button" className="btn-ghost sm" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? 'Hide summary' : 'Show summary'}</button>
      {open && <StepSummaryView summary={row.summary} />}
    </>}
  </li>;
}

/**
 * One row per plan step in the Build step (M4 slice 3, §6.10): its title, state, the commit it left, and what its agent
 * said it decided, expandable. A step whose run handed no summary says so plainly.
 */
export default function StepRows({ rows, isWaiting = false }: Props) {
  if (rows.length === 0) return null;
  return <ol className="factory-runs step-rows" aria-label="Plan steps">
    {rows.map(row => <Row key={row.index} row={row} isWaiting={isWaiting} />)}
  </ol>;
}

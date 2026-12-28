import { useState } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { Link } from 'react-router';
import { runCost } from '../../costDisplay';
import { formatEventTime } from '../../format';
import CostText from '../CostText';
import { runDuration, shortRunId } from '../Runs';
import { CostAmounts } from './WorkItemCost';
import { costsOf, runState, timesOf, type RunGroup, type RunRow } from './runGroups';

/** A run by the end of its ID, which is the part that differs; the whole ID is the tooltip. */
export function RunLink({ runId }: { runId: string }) {
  return <Link className="mono" title={runId} to={`/runs/${encodeURIComponent(runId)}`}>{shortRunId(runId)}</Link>;
}

function Run({ row: { run, type, purpose } }: { row: RunRow }) {
  const state = runState(run.status);
  return <tr>
    <td className="nowrap"><RunLink runId={run.runId} /></td>
    <td className="nowrap">{type}</td>
    <td>{purpose || '—'}</td>
    <td>{state ? <span className={`pill ${state.pill}`}><span className="glyph" aria-hidden="true"></span>{state.label}</span> : '—'}
      {run.failure && <div className="prov-sub">{run.failure}</div>}</td>
    <td className="nowrap">{formatEventTime(run.startedAt ?? undefined) || '—'}</td>
    <td className="nowrap">{runDuration(timesOf(run))}</td>
    <td className="cell-r"><CostText cost={runCost(run.cost, run.listCost)} /></td>
  </tr>;
}

function Group({ group, isOpen, toggle }: { group: RunGroup; isOpen: boolean; toggle: () => void }) {
  const Chevron = isOpen ? ChevronDown : ChevronRight;
  return <tbody>
    <tr className="run-group">
      <th colSpan={6} scope="rowgroup"><button type="button" className="row-toggle" aria-expanded={isOpen} onClick={toggle}>
        <Chevron size={14} aria-hidden="true" /> {group.title} <span className="count">{group.rows.length}</span>
      </button></th>
      <td className="cell-r"><CostAmounts costs={costsOf(group.rows.map(row => row.run))} /></td>
    </tr>
    {isOpen && group.rows.map(row => <Run key={row.run.runId} row={row} />)}
  </tbody>;
}

/** Every run of the item with what it was for, how it ended and what it cost. The first group is open, and stays open when a group appears above it. */
export default function BuildRuns({ groups }: { groups: RunGroup[] }) {
  const [open, setOpen] = useState<Partial<Record<RunGroup['id'], boolean>>>({});
  const first = groups[0];
  if (!first) return null;
  if (open[first.id] === undefined) setOpen({ ...open, [first.id]: true });
  return <div className="prov-scroll">
    <table className="prov-table run-table" aria-label="Runs">
      <thead><tr><th>Run</th><th>Type</th><th>For</th><th>Status</th><th>Started</th><th>Time</th><th className="cell-r">Cost</th></tr></thead>
      {groups.map(group => {
        const isOpen = open[group.id] === true && group.id === first.id;
        return <Group key={group.id} group={group} isOpen={isOpen} toggle={() => setOpen({ ...open, [group.id]: !isOpen })} />;
      })}
    </table>
  </div>;
}

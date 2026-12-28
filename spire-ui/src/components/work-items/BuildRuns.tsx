import { Check, TriangleAlert, X } from 'lucide-react';
import { Link } from 'react-router';
import { runCost, shortened } from '../../costDisplay';
import { formatShortTime } from '../../format';
import CostText from '../CostText';
import { runDuration } from '../Runs';
import Fold from './Fold';
import SoftPill, { type PillTone } from './SoftPill';
import { CostAmounts } from './WorkItemCost';
import { plural } from './roundWords';
import { costsOf, runName, timesOf, totalTime, type RunGroup, type RunRow } from './runGroups';

const ICONS: Partial<Record<PillTone, typeof Check>> = { good: Check, crit: X, warn: TriangleAlert };

interface LinkProps {
  runId: string;
  /** Said in place of the short ID. */
  text?: string;
}

/** A run by the part of its ID that differs; the whole ID is the tooltip. */
export function RunLink({ runId, text }: LinkProps) {
  return <Link className={text ? undefined : 'mono'} title={runId} to={`/runs/${encodeURIComponent(runId)}`}>{text ?? runName(runId)}</Link>;
}

function Outcome({ row: { run, outcome } }: { row: RunRow }) {
  if (!outcome) return <>—</>;
  const Icon = ICONS[outcome.tone];
  return <>
    <SoftPill tone={outcome.tone} icon={Icon && <Icon size={12} aria-hidden="true" />}>{outcome.label}</SoftPill>
    {run.failure && <div className="prov-sub">{run.failure}</div>}
  </>;
}

function Run({ row }: { row: RunRow }) {
  const { run, type, purpose } = row;
  const known = run.listCost?.millicents ?? run.cost.millicents ?? 0;
  return <tr>
    <td><RunLink runId={run.runId} /></td>
    <td className="nowrap">{type}</td>
    <td className="purpose">{purpose || '—'}</td>
    <td><Outcome row={row} /></td>
    <td className="nowrap dim">{formatShortTime(run.startedAt ?? undefined) || '—'}</td>
    <td className="num dim" title={runDuration(timesOf(run))}>{totalTime([run])}</td>
    <td className="num"><CostText cost={shortened(runCost(run.cost, run.listCost), known)} /></td>
  </tr>;
}

/** How many runs, and that they all passed when they did. */
function noteOf({ id, rows }: RunGroup, repairs: string | null): string {
  const isPassed = id === 'steps' && rows.every(row => row.outcome?.label === 'Passed');
  return [`${plural(rows.length, 'run')}${isPassed ? ', all passed' : ''}`, id === 'repairs' && repairs].filter(Boolean).join(' · ');
}

interface Props {
  groups: RunGroup[];
  /** How many repairs of the item's limit are used; null when it is not known. */
  repairs?: string | null;
}

/** Every run of the item with what it was for, how it ended and what it cost. The first group starts open. */
export default function BuildRuns({ groups, repairs = null }: Props) {
  return <>{groups.map((group, index) => <Fold key={group.id} title={group.title} note={noteOf(group, repairs)} isOpen={index === 0} isFlush
    end={<CostAmounts costs={costsOf(group.rows.map(row => row.run))} isShort />}>
    <div className="prov-scroll"><table className="step-table" aria-label={group.title}>
      <thead><tr><th>Run</th><th>Type</th><th>For</th><th>Status</th><th>Started</th><th className="num">Time</th><th className="num">Cost</th></tr></thead>
      <tbody>{group.rows.map(row => <Run key={row.run.runId} row={row} />)}</tbody>
    </table></div>
  </Fold>)}</>;
}

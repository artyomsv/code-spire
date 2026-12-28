import { useId, useState } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { formatEventTime } from '../../format';
import { RunLink } from './BuildRuns';
import { CostAmounts } from './WorkItemCost';
import { costsOf, runIdsOf, totalTime } from './runGroups';
import { useOpenRows } from './useOpenRows';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView } from './workPreparationApi';
import { isConflict, isReplaced, nounOf, plural, remainingOf, resultOf, whyEnded } from './roundWords';

const SHOWN = 6;
const COLUMNS = ['Round', 'Had to fix', 'Result', 'Commit', 'When', 'Time', 'Cost', 'Run'];

const short = (sha: string) => sha.slice(0, 7);

/** What the round was given and what came of it: its heads, why it ended, the targets, and what the fixer left. */
function RoundDetail({ round, isLaterRound }: { round: ReviewFixView; isLaterRound: boolean }) {
  const why = whyEnded(round);
  const noun = nounOf(round);
  return <>
    <p className="factory-note">from <code>{short(round.reviewedHead)}</code>{round.fixedHead && <> to <code>{short(round.fixedHead)}</code></>}
      {round.verification && <> · verify {round.verification.toLowerCase()}</>}</p>
    {why && <p className="factory-note">{why}</p>}
    {isLaterRound && <p className="factory-note">A later round replaced this one.</p>}
    <ul className="round-targets" aria-label={`Targets of round ${round.round}`}>{round.targets.map(target => <li key={target.number}>
      T{target.number} · {round.targetKind !== 'findings' ? (isConflict(target) ? 'merge conflict' : 'failed check') : <>
        {target.severity.toLowerCase()}{target.blocking && ' · blocks approval'} · <code>{target.location}</code>: {target.message}
      </>}
    </li>)}</ul>
    {round.left.length > 0 && <>
      <p className="factory-note">The fixer left {round.left.length === 1 ? `one ${noun}` : plural(round.left.length, noun)}:</p>
      <ul className="round-targets">{round.left.map(left => <li key={left.number}>T{left.number}: {left.reason}</li>)}</ul>
    </>}
  </>;
}

interface RowProps {
  round: ReviewFixView;
  /** The item's runs; those of the round are found by their IDs. */
  runs: WorkItemRun[];
  isLaterRound: boolean;
  isOpen: boolean;
  toggle: () => void;
}

function RoundRow({ round, runs, isLaterRound, isOpen, toggle }: RowProps) {
  const id = useId();
  const Chevron = isOpen ? ChevronDown : ChevronRight;
  const remaining = remainingOf(round);
  const ids = runIdsOf(round);
  const own = runs.filter(run => ids.includes(run.runId));
  // A run that the page does not know yet would make the sum too small.
  const isKnown = own.length > 0 && own.length === ids.length;
  return <>
    <tr>
      <th scope="row"><button type="button" className="row-toggle" aria-expanded={isOpen} aria-controls={id} onClick={toggle}>
        <Chevron size={14} aria-hidden="true" /> Round {round.round}</button></th>
      <td className="nowrap">{plural(round.targets.length, nounOf(round))}</td>
      <td>{resultOf(round)}{remaining && <div className="prov-sub">{remaining}</div>}</td>
      <td>{round.fixedHead ? <code>{short(round.fixedHead)}</code> : '—'}</td>
      <td className="nowrap">{formatEventTime(round.createdAt)}</td>
      <td className="nowrap">{isKnown ? totalTime(own) : '—'}</td>
      <td>{isKnown ? <CostAmounts costs={costsOf(own)} /> : '—'}</td>
      <td className="nowrap">{ids.length === 0 ? '—' : ids.map(runId => <div key={runId}><RunLink runId={runId} /></div>)}</td>
    </tr>
    <tr id={id} hidden={!isOpen}><td colSpan={COLUMNS.length}><RoundDetail round={round} isLaterRound={isLaterRound} /></td></tr>
  </>;
}

/** The repair rounds of this attempt, the newest first. The server sends the oldest first. */
export default function RoundRows({ rounds, runs }: { rounds: ReviewFixView[]; runs: WorkItemRun[] }) {
  const [isWhole, setWhole] = useState(false);
  const newestFirst = rounds.map((round, index) => ({ round, isLaterRound: isReplaced(round, rounds.slice(index + 1)) })).reverse();
  const { open, setRow, reach } = useOpenRows(SHOWN);
  const shown = isWhole ? newestFirst : newestFirst.slice(0, reach(newestFirst.map(({ round }) => round.id)));
  const hidden = rounds.length - shown.length;
  return <>
    <div className="prov-scroll"><table className="prov-table run-table" aria-label="Review fix rounds">
      <thead><tr>{COLUMNS.map(name => <th key={name}>{name}</th>)}</tr></thead>
      <tbody>{shown.map(({ round, isLaterRound }) => <RoundRow key={round.id} round={round} isLaterRound={isLaterRound} runs={runs}
        isOpen={open.has(round.id)} toggle={() => setRow(round.id, !open.has(round.id))} />)}</tbody>
    </table></div>
    {hidden > 0 && <button type="button" className="btn-ghost sm" onClick={() => setWhole(true)}>Show {hidden} earlier {hidden === 1 ? 'round' : 'rounds'}</button>}
  </>;
}

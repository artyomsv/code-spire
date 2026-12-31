import CheckExplanation from './CheckExplanation';
import { useId, useState } from 'react';
import { Check, ChevronDown, ChevronRight, CircleSlash, Clock3, GitMerge, UserRound, X } from 'lucide-react';
import { formatShortTime } from '../../format';
import { RunLink } from './BuildRuns';
import SoftPill from './SoftPill';
import { CostAmounts } from './WorkItemCost';
import { costsOf, runIdsOf, totalTime } from './runGroups';
import { useOpenRows } from './useOpenRows';
import type { DeliveredPush } from './workItemDetailTypes';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView } from './workPreparationApi';
import { isConflict, isReplaced, notFixed, nounOf, plural, pushOf, remainingOf, resultOf, targetsOf, whyEnded } from './roundWords';

const SHOWN = 6;
const COLUMNS = 8;
const ICONS = new Map([['fixing', Clock3], ['done', Check], ['handed', UserRound], ['ended', CircleSlash], ['ci_failed', X], ['conflicted', GitMerge]]);

const short = (sha: string) => sha.slice(0, 7);

/** What the round was given and what came of it: its heads, why it ended, the targets, and what the fixer left. */
function RoundDetail({ round, isLaterRound }: { round: ReviewFixView; isLaterRound: boolean }) {
  const why = whyEnded(round);
  const noun = nounOf(round);
  return <>
    {round.verification && <p className="factory-note">Verify: {round.verification.toLowerCase()}</p>}
    {why && <p className="factory-note">{why}</p>}
    {isLaterRound && <p className="factory-note">A later round replaced this one.</p>}
    <ul className="round-targets" aria-label={`Targets of round ${round.round}`}>{round.targets.map(target => <li key={target.number}>
      T{target.number} · {round.targetKind !== 'findings' ? (isConflict(target) ? 'merge conflict' : 'failed check') : <>
        {target.severity.toLowerCase()}{target.blocking && ' · blocks approval'} · <code>{target.location}</code>: {target.message}
      </>}
    </li>)}</ul>
    {round.left.length > 0 && <>
      <p className="factory-note">The fixer left {round.left.length === 1 ? `one ${noun}` : plural(round.left.length, noun)}:</p>
      {round.targetKind === 'checks' && <p className="factory-note">Outstanding on reviewed commit <code>{short(round.reviewedHead)}</code></p>}
      <ul className="round-targets">{round.left.map(left => {
        const conflict = round.targetKind === 'conflict' || round.targets.some(target => target.number === left.number && isConflict(target));
        const check = round.outstanding?.find(entry => entry.number === left.number);
        return <li key={left.number}>T{left.number}: {round.targetKind === 'findings' ? left.reason : conflict ? 'Conflict unresolved'
          : <CheckExplanation check={check ?? { number: left.number }} />}</li>;
      })}</ul>
    </>}
  </>;
}

function RoundResult({ round, push }: { round: ReviewFixView; push?: DeliveredPush }) {
  const { label, tone } = resultOf(round, push);
  const Icon = round.superseded ? CircleSlash : ICONS.get(round.state);
  // What the fixer left says more than how many the next review still held.
  const rest = notFixed(round) ?? (round.state === 'ci_failed' ? null : remainingOf(round));
  return <>
    <SoftPill tone={tone} icon={Icon && <Icon size={12} aria-hidden="true" />}>{label}</SoftPill>
    {rest && <div className="round-rest">{rest}</div>}
  </>;
}

interface RowProps {
  round: ReviewFixView;
  /** The item's runs; those of the round are found by their IDs. */
  runs: WorkItemRun[];
  /** What the item's history says this round pushed. */
  push?: DeliveredPush;
  isLaterRound: boolean;
  isOpen: boolean;
  toggle: () => void;
}

function RoundRow({ round, runs, push, isLaterRound, isOpen, toggle }: RowProps) {
  const id = useId();
  const Chevron = isOpen ? ChevronDown : ChevronRight;
  const ids = runIdsOf(round);
  const own = runs.filter(run => ids.includes(run.runId));
  // A run that the page does not know yet would make the sum too small, and an older server names the last run only.
  const isKnown = round.runIds !== undefined && own.length > 0 && own.length === ids.length;
  const pushed = round.fixedHead ?? push?.head ?? round.waitingHead;
  return <>
    <tr className={round.state === 'fixing' && !round.superseded ? 'is-now' : undefined}>
      <th scope="row"><button type="button" className="row-toggle" aria-label={`Round ${round.round}`} aria-expanded={isOpen} aria-controls={id} onClick={toggle}>
        {round.round} <Chevron size={14} aria-hidden="true" /></button></th>
      <td>{targetsOf(round) || '—'}</td>
      <td><RoundResult round={round} push={push} /></td>
      <td className="nowrap"><code>{short(round.reviewedHead)}</code>{pushed && <> → <code>{short(pushed)}</code></>}</td>
      <td className="nowrap dim">{formatShortTime(round.createdAt)}</td>
      <td className="num dim">{isKnown ? totalTime(own) : '—'}</td>
      <td className="num">{isKnown ? <CostAmounts costs={costsOf(own)} isShort /> : '—'}</td>
      <td className="nowrap">{ids.map((runId, index) => <div key={runId}><RunLink runId={runId} text={index === 0 ? 'Run' : `Run ${index + 1}`} /></div>)}</td>
    </tr>
    <tr id={id} hidden={!isOpen}><td colSpan={COLUMNS}><RoundDetail round={round} isLaterRound={isLaterRound} /></td></tr>
  </>;
}

/** The repair rounds of this attempt, the newest first. The server sends the oldest first. */
export default function RoundRows({ rounds, runs, pushes }: { rounds: ReviewFixView[]; runs: WorkItemRun[]; pushes?: DeliveredPush[] | null }) {
  const [isWhole, setWhole] = useState(false);
  const newestFirst = rounds.map((round, index) => ({ round, isLaterRound: isReplaced(round, rounds.slice(index + 1)) })).reverse();
  const { open, setRow, reach } = useOpenRows(SHOWN);
  const shown = isWhole ? newestFirst : newestFirst.slice(0, reach(newestFirst.map(({ round }) => round.id)));
  const hidden = rounds.length - shown.length;
  return <>
    <div className="prov-scroll"><table className="step-table" aria-label="Review fix rounds">
      <thead><tr><th>Round</th><th>Had to fix</th><th>Result</th><th>Commit</th><th>Started</th><th className="num">Time</th><th className="num">Cost</th><th><span className="sr-only">Run</span></th></tr></thead>
      <tbody>{shown.map(({ round, isLaterRound }) => <RoundRow key={round.id} round={round} isLaterRound={isLaterRound} runs={runs} push={pushOf(round, pushes)}
        isOpen={open.has(round.id)} toggle={() => setRow(round.id, !open.has(round.id))} />)}</tbody>
    </table></div>
    {hidden > 0 && <button type="button" className="work-btn" onClick={() => setWhole(true)}>Show {hidden} earlier {hidden === 1 ? 'round' : 'rounds'}</button>}
  </>;
}

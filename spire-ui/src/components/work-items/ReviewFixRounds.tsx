import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { workReviewFixes, type ReviewFixTarget, type ReviewFixView } from './workPreparationApi';
import { workKeys } from './workQueries';
import { LIMITS, landNote } from './workJourney';
import { roundReason, workReason } from './workReasons';
import CheckLogWarning from './CheckLogWarning';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'events'>;

/** The milestones a review fix writes; an attempt without one has no round to show, so the page asks nothing. */
export const REVIEW_FIX_EVENTS = ['REVIEW_FIX_REQUESTED', 'REVIEW_FIX_HANDED'];

const STATE_WORDS: Record<ReviewFixView['state'], string> = { fixing: 'fixing', done: 'pushed and reviewed again', handed: 'handed to you',
  ended: 'ended with the item', ci_failed: 'CI failed on the push', conflicted: 'pushed, then the pull request conflicted again' };

const isConflict = (target: ReviewFixTarget) => target.key === 'conflict';

/** Why the round ended. A hand-off at a limit has the name of the limit as its note. */
function reasonOf(reason: string, note: string | null): string {
  return note && LIMITS[note] ? `${workReason(reason)} ${landNote(note)}` : roundReason(reason, note);
}

/** What the round counts: a round that repairs failed checks and a conflict in one run counts both. */
function nounOf({ targetKind, targets }: ReviewFixView): string {
  if (targetKind === 'findings') return 'finding';
  if (targetKind === 'conflict') return 'conflict';
  return targets.some(isConflict) ? 'problem' : 'check';
}

/** A Recheck also sets a round aside when nothing starts after it, so only a later round of the same commit replaced it. */
const isReplaced = (round: ReviewFixView, later: ReviewFixView[]) => round.superseded === true && later.some(next => next.reviewedHead === round.reviewedHead);

const short = (sha: string | null) => sha ? sha.slice(0, 7) : null;

/**
 * Each round of the review fix loop of this attempt (artyomsv/code-spire#623): the head the review held, what the round
 * was asked to fix, its run and verify, the head the next review saw and how many targets it still held, what the fixer
 * left and why the item was handed over. Read only when the attempt has a round; re-read on the item's change notice.
 */
export default function ReviewFixRounds({ item }: { item: Item }) {
  const any = item.events.some(event => REVIEW_FIX_EVENTS.includes(event.type) && event.generation === item.generation);
  const rounds = useQuery({ queryKey: workKeys.reviewFixes(item.id), queryFn: () => workReviewFixes(item.id), enabled: any });
  if (!any) return null;
  if (rounds.error) return <p className="prov-error" role="alert">Review fix rounds unavailable: {String(rounds.error)}</p>;
  if (!rounds.data) return <p className="prov-note" role="status" aria-busy="true">Loading review fix rounds…</p>;
  const { rounds: made, logNotice } = rounds.data;
  return <>
    {logNotice && <CheckLogWarning notice={logNotice} />}
    {made.length > 0 && <ol className="factory-runs" aria-label="Review fix rounds">
      {made.map((round, index) => <li key={round.id}><RoundDetails round={round} isReplaced={isReplaced(round, made.slice(index + 1))} /></li>)}
    </ol>}
  </>;
}

<<<<<<< HEAD
function roundNote({ reason, note }: ReviewFixView): string | null {
  if (!note) return null;
  if (reason === 'review_fix_stopped' && (note === 'publication_failed' || !/^[a-z][a-z0-9_]*$/.test(note))) return null;
  if (reason !== 'review_fix_forge_refused' && reason !== 'review_fix_publication_failed') return workReason(note);
  switch (note) {
    case 'ACCESS': return 'Write access denied';
    case 'POLICY': return 'Branch policy';
    case 'INTERNAL': return 'Internal forge error';
    case 'NON_FAST_FORWARD': return 'Branch moved';
    case 'PUSH_TRANSPORT_FAILED': return 'Connection failed';
    case 'CHECKPOINT_MISSING': return 'The finished repair is no longer available';
    case 'GATE_REFUSED': return 'Publication gate refused';
    default: return null;
  }
}

function RoundDetails({ round }: { round: ReviewFixView }) {
  const note = roundNote(round);
  const legacyFailure = round.reason === 'review_fix_stopped' && round.note === 'publication_failed';
=======
function RoundDetails({ round, isReplaced }: { round: ReviewFixView; isReplaced: boolean }) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
  const noun = nounOf(round);
  const count = round.targets.length;
  return <div>
    <strong>Round {round.round}</strong> · {round.superseded ? 'superseded by Recheck' : STATE_WORDS[round.state]} · from <code>{short(round.reviewedHead)}</code>
    {round.fixedHead && <> to <code>{short(round.fixedHead)}</code></>}
    {' · '}{formatEventTime(round.createdAt)}
    {round.runId && <> · <Link to={`/runs/${encodeURIComponent(round.runId)}`}>Open run</Link></>}
    {round.verification && <> · verify {round.verification.toLowerCase()}</>}
    <Remaining round={round} />
<<<<<<< HEAD
    {legacyFailure ? <p className="factory-note">{round.superseded
      ? 'The forge refused the repair push. Recheck confirmed the branch was still at the reviewed commit.'
      : 'Publication failed. Recheck and resume checks the run and branch before allowing a new repair within the item limits.'}</p>
      : round.reason && <p className="factory-note">{workReason(round.reason)}{note && <> ({note})</>}</p>}
=======
    {round.reason && <p className="factory-note">{reasonOf(round.reason, round.note)}</p>}
    {isReplaced && <p className="factory-note">A later round replaced this one.</p>}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    {round.sameModel && <p className="prov-sub">The fix and the review use the same model, so the review may agree with the fix too easily.</p>}
    <details><summary>{count} {noun}{count !== 1 && 's'} to fix</summary>
      <ul>{round.targets.map(target => <li key={target.number}>
        T{target.number} · {round.targetKind !== 'findings' ? <>{isConflict(target) ? 'merge conflict' : 'failed check'}</> : <>
          {target.severity.toLowerCase()}{target.blocking && ' · blocks approval'} · <code>{target.location}</code>: {target.message}
        </>}
      </li>)}</ul>
    </details>
    {round.left.length > 0 && <div className="factory-note">The fixer left {round.left.length === 1 ? 'one' : round.left.length} {noun}{round.left.length !== 1 && 's'}:
      <ul>{round.left.map(left => <li key={left.number}>T{left.number}: {left.reason}</li>)}</ul>
    </div>}
  </div>;
}

function Remaining({ round }: { round: ReviewFixView }) {
  if (round.state === 'ci_failed') return <> · review skipped · remaining count unknown</>;
  if (round.stillOpen === null) return round.targetKind === 'checks' && round.state === 'done' ? <> · remaining check count unknown</> : null;
  if (round.stillOpen === 0) return <> · every target resolved</>;
  return <> · {round.stillOpen} of {round.targets.length} still open</>;
}

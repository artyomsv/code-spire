import type { ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { actorLabel } from '../actorsApi';
import { JOURNEY, itemReason, journeyCells, landNote, landProgress, type Cell, type JourneyPhase } from './workJourney';
import { queueHint, queuePlace, queueText } from './workQueue';
import { workReason } from './workReasons';
import VerifyResult, { resultReason } from './VerifyResult';
import DeliveryEvidence from './DeliveryEvidence';
import DraftArtifact from './DraftArtifact';
import StepRows from './StepRows';
<<<<<<< HEAD
import ReviewFixRounds from './ReviewFixRounds';
import { STEPS_BINDING, workSteps } from './workPreparationApi';
import { workKeys } from './workQueries';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'phase' | 'workflowStatus' | 'reason' | 'effectiveModes' | 'profile' | 'appliedLabels' | 'ignoredLabels'
  | 'people' | 'operators' | 'preparation' | 'builds' | 'gate' | 'events' | 'progress' | 'land' | 'pushObservedAfterStop'>;

/** Proof only from this attempt. An entry that does not say its attempt is history, never current proof. */
const current = (item: Item, generation: number | undefined) => generation !== undefined && generation === item.generation;

const QUESTIONS: Record<JourneyPhase, string> = {
  intake: 'Picked up', spec: 'Specification', plan: 'Plan', build: 'Build', verify: 'Verify', deliver: 'Deliver', review: 'Review', land: 'Land',
};

/** Who decides a phase, in words: the strip's colours, said out loud for the steps. */
function modeWords(mode: string | undefined) {
  switch (mode) {
    case undefined: return 'not set';
    case 'off': return 'off';
    case 'approve': return 'asks a person';
    case 'draft_pr': return 'opens a draft pull request';
    case 'pr': return 'opens a pull request';
    case 'auto_if_green': return 'merges when checks pass';
    default: return 'runs by itself';
  }
}

/** A cell becomes a step state: the factory-step vocabulary plus the three states a run adds. */
function stepState(cell: Cell) {
  if (cell === 'done' || cell === 'now-done') return 'done';
  if (cell === 'now-waiting' || cell === 'now-running') return 'editing';
  if (cell === 'now-blocked') return 'missing';
  if (cell === 'now-failed') return 'failed';
  if (cell === 'now-stopped' || cell === 'now-ignored') return 'stopped';
  return 'later';
}

function Intake({ item }: { item: Item }) {
  return <>
    {item.profile ? <p className="factory-note">Profile <b>{item.profile.name} v{item.profile.version}</b></p> : <p className="factory-note">No profile selected</p>}
    {item.appliedLabels.map(label => {
      const person = item.people?.find(candidate => candidate.providerUserId === label.actorId);
      return <p key={label.label} className="factory-note"><span className="mono">{label.label}</span> added by {person ? actorLabel(person) : 'an unknown person'}
        {' '}<span className="prov-sub">{label.actorId}, {label.origin.toLowerCase().split('_').join(' ')}; profile version {label.profileVersion}</span></p>;
    })}
    {item.ignoredLabels.map(label => <p key={label.label} className="factory-note"><span className="mono">{label.label}</span> ignored: {workReason(label.reason)}</p>)}
  </>;
}

function Prepared({ item, part }: { item: Item; part: 'specification' | 'plan' }) {
  const artifact = item.preparation?.[part];
  if (!artifact) return null;
  const name = part === 'plan' ? 'Plan' : 'Specification';
  // A composed artifact is a snapshot this deployment keeps, not a second ticket somebody wrote: the
  // link is where the text came from, and editing that ticket does not change what was approved.
  return <p className="factory-note">
    {artifact.origin === 'STORED'
      ? <>{name} composed from <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a></>
      : <a href={artifact.location.link} target="_blank" rel="noreferrer">{name} #{artifact.location.issueKey}</a>}
    {part === 'plan' ? ' · one step' : ''} · pinned <span className="mono">{artifact.sha256.slice(0, 12)}</span>
  </p>;
}

/**
 * A recorded subject as the person it names: an operator by the name they signed in with, a forge person by handle,
 * otherwise the id itself, so the record stays readable for an operator never seen on this dashboard.
 */
export function personName(item: Item, subject: string | null | undefined) {
  if (!subject) return 'an unknown actor';
  const operator = item.operators?.find(candidate => candidate.subject === subject);
  if (operator) return operator.displayName || operator.username || subject;
  const person = item.people?.find(candidate => candidate.providerUserId === subject);
  return person ? actorLabel(person) : subject;
}

const When = ({ at }: { at: string }) => <time dateTime={at}>{formatEventTime(at)}</time>;
const latestFirst = (left: { sequence: number }, right: { sequence: number }) => right.sequence - left.sequence;

/** Each decision of this attempt, latest first, with who, when and, at land, the head it approved (issue #62). */
function Decisions({ item, phase }: { item: Item; phase: string }) {
  const resolved = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && current(item, event.generation)).sort(latestFirst);
  const earlier = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && !current(item, event.generation)).length;
  const open = item.gate?.state === 'OPEN' && item.gate.phase === phase;
  return <>
    {open && <p className="factory-note">Waiting for the {phase} decision.</p>}
    {resolved.map(event => <p key={event.sequence} className="factory-note">
      {phase} decision: {(event.gateState ?? 'recorded').toLowerCase()} by {personName(item, event.resolver)} · <When at={event.occurredAt} />
      {phase === 'land' && event.gateArtifact && <> · head <code>{event.gateArtifact.slice(0, 7)}</code></>}
    </p>)}
    {earlier > 0 && <p className="prov-sub">{earlier === 1 ? '1 decision' : `${earlier} decisions`} from another attempt, in the history below</p>}
  </>;
}

/**
 * The plan's steps, one row each (M4 slice 3, §6.10), read only for a plan built step by step, so a one-step item asks
 * the server nothing. Read again on the item's change notice: a step's summary is written without an item event.
 */
function PlanSteps({ item }: { item: Item }) {
  const stepped = item.preparation?.bindingVersion === STEPS_BINDING;
  const steps = useQuery({ queryKey: workKeys.steps(item.id), queryFn: () => workSteps(item.id), enabled: stepped });
  return stepped ? <StepRows rows={steps.data?.rows ?? []} /> : null;
}

function Build({ item }: { item: Item }) {
  const all = item.builds ?? [];
  const builds = all.filter(build => current(item, build.generation));
  const earlier = all.length - builds.length;
  const recorded = item.progress?.execution;
  const execution = recorded && current(item, recorded.build.generation) ? recorded : null;
  return <>
    <p className="factory-note">Runs recorded: {builds.filter(build => build.runId !== null).length}</p>
    {earlier > 0 && <p className="prov-sub">{earlier === 1 ? '1 dispatch' : `${earlier} dispatches`} from an earlier attempt</p>}
    {builds.length > 0 && <ul className="factory-runs" aria-label="Build dispatches">{builds.map(build => <li key={build.attemptId}>
      {build.runId ? <Link to={`/runs/${encodeURIComponent(build.runId)}`}>Open run</Link> : 'Build dispatch pending'} · {build.state}
      {build.reason && <> · {workReason(build.reason)}</>}
    </li>)}</ul>}
    {execution && <p className="factory-note">Built commit <code>{execution.head}</code>{execution.pullRequest ? '' : item.pushObservedAfterStop ? ' · push confirmed after Stop' : ' · held, not pushed'}</p>}
    <PlanSteps item={item} />
  </>;
}

function Delivery({ item, phase }: { item: Item; phase: 'verify' | 'deliver' | 'review' }) {
  const execution = item.progress?.execution;
  if (!execution || !current(item, execution.build.generation)) return null;
  // The outcome decides the look: a recorded attempt is not a pass (M4).
  if (phase === 'verify') return execution.verification
    ? <VerifyResult verification={execution.verification} />
    : <p className="factory-note">{execution.verificationAttempt ? 'Verification recorded without a result' : 'Verification not recorded'}</p>;
  if (phase === 'review') {
    if (!execution.reviewId) return null;
    // "review::<workspace>/<slug>#<pr>" — the review page shows how the review was posted (ADR-047).
    const review = /^review::(.+)\/([^/#]+)#(\d+)$/.exec(execution.reviewId);
    const href = review ? `#/r/${review[1]}/${review[2]}/${review[3]}` : null;
    return <p className="factory-note">Review recorded for this build.{href && <> <a href={href}>Open the review</a> to see how it was posted.</>}</p>;
  }
  const pr = execution.pullRequest;
  if (!pr) return null;
  const name = pr.draft === true ? 'Draft pull request' : pr.draft === false ? 'Pull request' : 'Pull request · draft state unknown';
  return <p className="factory-note"><a href={pr.url} target="_blank" rel="noreferrer">{name} #{pr.number}</a></p>;
}

/** Each build of this attempt that went on although its checks did not run, latest first: who accepted it, or that nobody was asked. */
function AcceptedUnverified({ item }: { item: Item }) {
  const accepted = item.events.filter(event => ['VERIFY_ACCEPTED', 'VERIFY_SKIPPED'].includes(event.type) && current(item, event.generation)).sort(latestFirst);
  return <>{accepted.map(event => <p key={event.sequence} className="factory-note">
    {event.type === 'VERIFY_SKIPPED' ? 'Skipped: no check commands are set' : <>Accepted unverified by {personName(item, event.resolver)}</>} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

/** Where the merge stands (spec §7.10), and the land row's note, which may ask the operator to act after completion. */
function Land({ item }: { item: Item }) {
  const text = landProgress(item);
  const note = landNote(item.land?.note);
  return <>
    {text && <p className="factory-note">{text}</p>}
    {note && <p className="factory-note">{note}</p>}
  </>;
}

const LAND_COMMANDS = new Map([['LAND_STOPPED', 'Land stopped'], ['LAND_RETRY_REQUESTED', 'Land retry requested']]);

/** Stop land and Retry land of this attempt, latest first, each with its operator, time and note (issue #66). */
function LandCommands({ item }: { item: Item }) {
  const commands = item.events.filter(event => LAND_COMMANDS.has(event.type) && current(item, event.generation)).sort(latestFirst);
  return <>{commands.map(event => <p key={event.sequence} className="factory-note">
    {LAND_COMMANDS.get(event.type)} by {personName(item, event.operator)} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

function Evidence({ item, phase }: { item: Item; phase: JourneyPhase }) {
  switch (phase) {
    case 'intake': return <Intake item={item} />;
    case 'spec': return <><Prepared item={item} part="specification" /><DraftArtifact item={item} part="spec" /></>;
    case 'plan': return <><Prepared item={item} part="plan" /><DraftArtifact item={item} part="plan" /><Decisions item={item} phase="plan" /></>;
    case 'build': return <Build item={item} />;
    case 'land': return <><Land item={item} /><LandCommands item={item} /><Decisions item={item} phase="land" /></>;
    case 'verify': return <><Delivery item={item} phase="verify" /><AcceptedUnverified item={item} /></>;
    case 'review': return <><Delivery item={item} phase="review" /><ReviewFixRounds item={item} /></>;
    default: return <Delivery item={item} phase={phase} />;
  }
}

/**
 * The item as its journey: eight numbered steps in order, like the repository's factory setup. Done
 * steps carry their proof, the current step carries why it stands where it does and what a person can
 * do, and later steps say who will decide them. The page is the answer to "where is this and what next".
 */
export default function WorkItemSteps({ item, current: actions }: { item: Item; current: ReactNode }) {
  const cells = journeyCells(item);
  const hasCurrent = cells.some(cell => cell.startsWith('now-'));
  // A land fix runs in the build, verify, deliver and review steps, but it is land's attempt, so the Land step says so.
  const landSays = landProgress(item) !== null;
  return <><ol className="factory-steps work-steps" aria-label="Journey">
    {JOURNEY.map((phase, index) => {
      const cell = cells[index];
      const now = cell.startsWith('now-');
      const later = cell.startsWith('later-');
      return <li key={phase} className={`factory-step ${stepState(cell)}`} aria-label={`Step ${index + 1}: ${QUESTIONS[phase]}`} aria-current={now ? 'step' : undefined}>
        <span className="factory-num" aria-hidden="true">{index + 1}</span>
        <div className="factory-card">
          <div className="factory-top">
            <span className="factory-q">{QUESTIONS[phase]}</span>
            <span className="factory-k">{phase} · {modeWords(item.effectiveModes?.[phase.toUpperCase()])}</span>
          </div>
          {(!later || phase === 'land' && landSays) && <div className="factory-body">
            {now && <p className="work-reason">{workReason(item.reason)}</p>}
            <Evidence item={item} phase={phase} />
            {now && actions}
          </div>}
        </div>
      </li>;
    })}
  </ol>
  {!hasCurrent && <div className="work-actions work-finished" aria-label="After the journey">{actions}</div>}
  </>;
}
=======
import ReviewFindings from './ReviewFindings';
import LandBlocks from './LandBlocks';
import ReviewFixRounds from './ReviewFixRounds';
import { STEPS_BINDING, workSteps } from './workPreparationApi';
import { workKeys } from './workQueries';
import { deliveredPullRequest } from './workReviewApi';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'phase' | 'workflowStatus' | 'reason' | 'effectiveModes' | 'profile' | 'appliedLabels' | 'ignoredLabels'
  | 'people' | 'operators' | 'preparation' | 'builds' | 'gate' | 'events' | 'progress' | 'land' | 'queue' | 'preparing' | 'pullRequest' | 'limitStop'>;

/** Proof only from this attempt. An entry that does not say its attempt is history, never current proof. */
const current = (item: Item, generation: number | undefined) => generation !== undefined && generation === item.generation;

const QUESTIONS: Record<JourneyPhase, string> = {
  intake: 'Picked up', spec: 'Specification', plan: 'Plan', build: 'Build', verify: 'Verify', deliver: 'Deliver', review: 'Review', land: 'Land',
};

/** Who decides a phase, in words: the strip's colours, said out loud for the steps. */
function modeWords(mode: string | undefined) {
  switch (mode) {
    case undefined: return 'not set';
    case 'off': return 'off';
    case 'approve': return 'asks a person';
    case 'draft_pr': return 'opens a draft pull request';
    case 'pr': return 'opens a pull request';
    case 'auto_if_green': return 'merges when checks pass';
    default: return 'runs by itself';
  }
}

/** A cell becomes a step state: the factory-step vocabulary plus the three states a run adds. */
function stepState(cell: Cell) {
  if (cell === 'done' || cell === 'now-done') return 'done';
  if (cell === 'now-waiting' || cell === 'now-queued' || cell === 'now-running') return 'editing';
  if (cell === 'now-blocked') return 'missing';
  if (cell === 'now-failed') return 'failed';
  if (cell === 'now-stopped' || cell === 'now-ignored') return 'stopped';
  return 'later';
}

/** Why the item stands at the current step. One that waits for a build slot has started its phase, but nothing runs. */
function CurrentReason({ item }: { item: Item }) {
  const place = queuePlace(item);
  if (!place) return <p className="work-reason">{itemReason(item)}</p>;
  return <>
    <p className="work-reason">{queueText(place)}</p>
    <p className="factory-note">{queueHint(place)}</p>
  </>;
}

function Intake({ item }: { item: Item }) {
  return <>
    {item.profile ? <p className="factory-note">Profile <b>{item.profile.name} v{item.profile.version}</b></p> : <p className="factory-note">No profile selected</p>}
    {item.appliedLabels.map(label => {
      const person = item.people?.find(candidate => candidate.providerUserId === label.actorId);
      return <p key={label.label} className="factory-note"><span className="mono">{label.label}</span> added by {person ? actorLabel(person) : 'an unknown person'}
        {' '}<span className="prov-sub">{label.actorId}, {label.origin.toLowerCase().split('_').join(' ')}; profile version {label.profileVersion}</span></p>;
    })}
    {item.ignoredLabels.map(label => <p key={label.label} className="factory-note"><span className="mono">{label.label}</span> ignored: {workReason(label.reason)}</p>)}
  </>;
}

function Prepared({ item, part }: { item: Item; part: 'specification' | 'plan' }) {
  const artifact = item.preparation?.[part];
  if (!artifact) return null;
  const name = part === 'plan' ? 'Plan' : 'Specification';
  // A composed artifact is a snapshot this deployment keeps, not a second ticket somebody wrote: the
  // link is where the text came from, and editing that ticket does not change what was approved.
  return <p className="factory-note">
    {artifact.origin === 'STORED'
      ? <>{name} composed from <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a></>
      : <a href={artifact.location.link} target="_blank" rel="noreferrer">{name} #{artifact.location.issueKey}</a>}
    {part === 'plan' ? ' · one step' : ''} · pinned <span className="mono">{artifact.sha256.slice(0, 12)}</span>
  </p>;
}

/**
 * A recorded subject as the person it names: an operator by the name they signed in with, a forge person by handle,
 * otherwise the id itself, so the record stays readable for an operator never seen on this dashboard.
 */
export function personName(item: Pick<Item, 'operators' | 'people'>, subject: string | null | undefined) {
  if (!subject) return 'an unknown actor';
  const operator = item.operators?.find(candidate => candidate.subject === subject);
  if (operator) return operator.displayName || operator.username || subject;
  const person = item.people?.find(candidate => candidate.providerUserId === subject);
  return person ? actorLabel(person) : subject;
}

const When = ({ at }: { at: string }) => <time dateTime={at}>{formatEventTime(at)}</time>;
const latestFirst = (left: { sequence: number }, right: { sequence: number }) => right.sequence - left.sequence;

/** Each decision of this attempt, latest first, with who, when and, at land, the head it approved (issue #62). */
function Decisions({ item, phase }: { item: Item; phase: string }) {
  const resolved = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && current(item, event.generation)).sort(latestFirst);
  const earlier = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && !current(item, event.generation)).length;
  const open = item.gate?.state === 'OPEN' && item.gate.phase === phase;
  return <>
    {open && <p className="factory-note">Waiting for the {phase} decision.</p>}
    {resolved.map(event => <p key={event.sequence} className="factory-note">
      {phase} decision: {(event.gateState ?? 'recorded').toLowerCase()} by {personName(item, event.resolver)} · <When at={event.occurredAt} />
      {phase === 'land' && event.gateArtifact && <> · head <code>{event.gateArtifact.slice(0, 7)}</code></>}
    </p>)}
    {earlier > 0 && <p className="prov-sub">{earlier === 1 ? '1 decision' : `${earlier} decisions`} from another attempt, in the history below</p>}
  </>;
}

/**
 * The plan's steps, one row each (M4 slice 3, §6.10), read only for a plan built step by step, so a one-step item asks
 * the server nothing. Read again on the item's change notice: a step's summary is written without an item event.
 */
function PlanSteps({ item }: { item: Item }) {
  const stepped = item.preparation?.bindingVersion === STEPS_BINDING;
  const steps = useQuery({ queryKey: workKeys.steps(item.id), queryFn: () => workSteps(item.id), enabled: stepped });
  return stepped ? <StepRows rows={steps.data?.rows ?? []} isWaiting={queuePlace(item) !== null} /> : null;
}

function Build({ item }: { item: Item }) {
  const all = item.builds ?? [];
  const builds = all.filter(build => current(item, build.generation));
  const earlier = all.length - builds.length;
  const recorded = item.progress?.execution;
  const execution = recorded && current(item, recorded.build.generation) ? recorded : null;
  return <>
    <p className="factory-note">Runs recorded: {builds.filter(build => build.runId !== null).length}</p>
    {earlier > 0 && <p className="prov-sub">{earlier === 1 ? '1 dispatch' : `${earlier} dispatches`} from an earlier attempt</p>}
    {builds.length > 0 && <ul className="factory-runs" aria-label="Build dispatches">{builds.map(build => <li key={build.attemptId}>
      {build.runId ? <Link to={`/runs/${encodeURIComponent(build.runId)}`}>Open run</Link> : 'Build dispatch pending'} · {build.state}
      {build.reason && <> · {workReason(build.reason)}</>}
    </li>)}</ul>}
    {execution && <p className="factory-note">Built commit <code>{execution.head}</code>{execution.pullRequest ? '' : ' · held, not pushed'}</p>}
    <PlanSteps item={item} />
  </>;
}

function Verification({ item }: { item: Item }) {
  const execution = item.progress?.execution;
  if (!execution || !current(item, execution.build.generation)) return null;
  // The outcome decides the look: a recorded attempt is not a pass (M4).
  return execution.verification
    ? <VerifyResult verification={execution.verification} reason={resultReason(item)} />
    : <p className="factory-note">{execution.verificationAttempt ? 'Verification recorded without a result' : 'Verification not recorded'}</p>;
}

/** Whether the review that let this build go on is recorded; {@link ReviewFindings} links the review itself. */
function ReviewRecorded({ item }: { item: Item }) {
  const execution = item.progress?.execution;
  if (!execution?.reviewId || !current(item, execution.build.generation)) return null;
  return <p className="factory-note">Review recorded for this build.</p>;
}

/** Each build of this attempt that went on although its checks did not run, latest first: who accepted it, or that nobody was asked. */
function AcceptedUnverified({ item }: { item: Item }) {
  const accepted = item.events.filter(event => ['VERIFY_ACCEPTED', 'VERIFY_SKIPPED'].includes(event.type) && current(item, event.generation)).sort(latestFirst);
  return <>{accepted.map(event => <p key={event.sequence} className="factory-note">
    {event.type === 'VERIFY_SKIPPED' ? 'Skipped: no check commands are set' : <>Accepted unverified by {personName(item, event.resolver)}</>} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

/** Where the merge stands (spec §7.10), and the land row's note, which may ask the operator to act after completion. */
function Land({ item }: { item: Item }) {
  const text = landProgress(item);
  const note = landNote(item.land?.note);
  const resolved = item.land?.threadsResolved ?? 0;
  const blocks = item.phase === 'land' && item.land?.handedOver ? item.land.blocks : null;
  return <>
    {text && <p className="factory-note">{text}</p>}
    {blocks && <LandBlocks blocks={blocks} />}
    {resolved > 0 && <p className="factory-note">{resolved} review {resolved === 1 ? 'thread' : 'threads'} resolved with this approval</p>}
    {note && <p className="factory-note">{note}</p>}
  </>;
}

const LAND_COMMANDS = new Map([['LAND_STOPPED', 'Land stopped'], ['LAND_RETRY_REQUESTED', 'Land retry requested']]);

/** Stop land and Retry land of this attempt, latest first, each with its operator, time and note (issue #66). */
function LandCommands({ item }: { item: Item }) {
  const commands = item.events.filter(event => LAND_COMMANDS.has(event.type) && current(item, event.generation)).sort(latestFirst);
  return <>{commands.map(event => <p key={event.sequence} className="factory-note">
    {LAND_COMMANDS.get(event.type)} by {personName(item, event.operator)} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

function Evidence({ item, phase }: { item: Item; phase: JourneyPhase }) {
  switch (phase) {
    case 'intake': return <Intake item={item} />;
    case 'spec': return <><Prepared item={item} part="specification" /><DraftArtifact item={item} part="spec" /></>;
    case 'plan': return <><Prepared item={item} part="plan" /><DraftArtifact item={item} part="plan" /><Decisions item={item} phase="plan" /></>;
    case 'build': return <Build item={item} />;
    case 'land': return <><Land item={item} /><LandCommands item={item} /><Decisions item={item} phase="land" /></>;
    case 'verify': return <><Verification item={item} /><AcceptedUnverified item={item} /></>;
    case 'review': return <><ReviewRecorded item={item} /><ReviewFindings item={item} /><ReviewFixRounds item={item} /></>;
    default: return <DeliveryEvidence item={item} />;
  }
}

/**
 * The item as its journey: eight numbered steps in order, like the repository's factory setup. Done
 * steps carry their proof, the current step carries why it stands where it does and what a person can
 * do, and later steps say who will decide them. The page is the answer to "where is this and what next".
 */
export default function WorkItemSteps({ item, current: actions }: { item: Item; current: ReactNode }) {
  const cells = journeyCells(item);
  const hasCurrent = cells.some(cell => cell.startsWith('now-'));
  // A land fix runs in the build, verify, deliver and review steps, but it is land's attempt, so the Land step says so.
  const landSays = landProgress(item) !== null;
  // A fix or a rebuild moves the item back before Deliver, and its pull request and review are still on the forge.
  const delivered = deliveredPullRequest(item) !== null;
  return <><ol className="factory-steps work-steps" aria-label="Journey">
    {JOURNEY.map((phase, index) => {
      const cell = cells[index];
      const now = cell.startsWith('now-');
      const later = cell.startsWith('later-');
      return <li key={phase} className={`factory-step ${stepState(cell)}`} aria-label={`Step ${index + 1}: ${QUESTIONS[phase]}`} aria-current={now ? 'step' : undefined}>
        <span className="factory-num" aria-hidden="true">{index + 1}</span>
        <div className="factory-card">
          <div className="factory-top">
            <span className="factory-q">{QUESTIONS[phase]}</span>
            <span className="factory-k">{phase} · {modeWords(item.effectiveModes?.[phase.toUpperCase()])}</span>
          </div>
          {(!later || phase === 'land' && landSays || delivered && (phase === 'deliver' || phase === 'review')) && <div className="factory-body">
            {now && <CurrentReason item={item} />}
            <Evidence item={item} phase={phase} />
            {now && actions}
          </div>}
        </div>
      </li>;
    })}
  </ol>
  {!hasCurrent && <div className="work-actions work-finished" aria-label="After the journey">{actions}</div>}
  </>;
}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

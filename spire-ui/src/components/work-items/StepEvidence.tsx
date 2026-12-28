import { Link } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { actorLabel } from '../actorsApi';
import { landNote, landProgress, type JourneyPhase } from './workJourney';
import { personName } from './personName';
import { queuePlace } from './workQueue';
import { workReason } from './workReasons';
import VerifyResult, { resultReason } from './VerifyResult';
import DeliveryEvidence from './DeliveryEvidence';
import DraftArtifact from './DraftArtifact';
import StepRows from './StepRows';
import ReviewFindings from './ReviewFindings';
import LandBlocks from './LandBlocks';
import ReviewFixRounds from './ReviewFixRounds';
import { STEPS_BINDING } from './workPreparationApi';
import { usePlanRows } from './usePlanRows';

export type StepItem = Pick<WorkItemDetail, 'id' | 'generation' | 'phase' | 'workflowStatus' | 'reason' | 'effectiveModes' | 'profile' | 'appliedLabels' | 'ignoredLabels'
  | 'people' | 'operators' | 'preparation' | 'builds' | 'gate' | 'events' | 'progress' | 'land' | 'queue' | 'preparing' | 'pullRequest' | 'limitStop' | 'pushObservedAfterStop'>;

/** Proof only from this attempt. An entry that does not say its attempt is history, never current proof. */
const current = (item: StepItem, generation: number | undefined) => generation !== undefined && generation === item.generation;

function Intake({ item }: { item: StepItem }) {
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

function Prepared({ item, part }: { item: StepItem; part: 'specification' | 'plan' }) {
  const artifact = item.preparation?.[part];
  if (!artifact) return null;
  const name = part === 'plan' ? 'Plan' : 'Specification';
  // A composed artifact is a snapshot this deployment keeps, not a second ticket somebody wrote: the
  // link is where the text came from, and editing that ticket does not change what was approved.
  return <p className="factory-note">
    {artifact.origin === 'STORED'
      ? <>{name} composed from <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a></>
      : <a href={artifact.location.link} target="_blank" rel="noreferrer">{name} #{artifact.location.issueKey}</a>}
    {part === 'plan' && item.preparation?.bindingVersion !== STEPS_BINDING ? ' · one step' : ''} · pinned <span className="mono">{artifact.sha256.slice(0, 12)}</span>
  </p>;
}

const When = ({ at }: { at: string }) => <time dateTime={at}>{formatEventTime(at)}</time>;
const latestFirst = (left: { sequence: number }, right: { sequence: number }) => right.sequence - left.sequence;

/** Each decision of this attempt, latest first, with who, when and, at land, the head it approved (issue #62). */
function Decisions({ item, phase }: { item: StepItem; phase: string }) {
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

/** The plan's steps, one row each (M4 slice 3, §6.10). */
function BuiltSteps({ item }: { item: StepItem }) {
  const { rows, problem } = usePlanRows(item);
  return <>
    {problem && <p className="factory-note">{problem}</p>}
    <StepRows rows={rows} isWaiting={queuePlace(item) !== null} />
  </>;
}

function Build({ item }: { item: StepItem }) {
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
    <BuiltSteps item={item} />
  </>;
}

function Verification({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  if (!execution || !current(item, execution.build.generation)) return null;
  // The outcome decides the look: a recorded attempt is not a pass (M4).
  return execution.verification
    ? <VerifyResult verification={execution.verification} reason={resultReason(item)} />
    : <p className="factory-note">{execution.verificationAttempt ? 'Verification recorded without a result' : 'Verification not recorded'}</p>;
}

/** Whether the review that let this build go on is recorded; {@link ReviewFindings} links the review itself. */
function ReviewRecorded({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  if (!execution?.reviewId || !current(item, execution.build.generation)) return null;
  return <p className="factory-note">Review recorded for this build.</p>;
}

/** Every build of a repository with no check commands skips them, so the lines would only repeat: one says how often. */
function SkippedChecks({ events }: { events: StepItem['events'] }) {
  const [latest] = events;
  if (!latest) return null;
  if (events.length > 1) return <p className="factory-note">Skipped {events.length} times: no check commands are set · last <When at={latest.occurredAt} /></p>;
  return <p className="factory-note">Skipped: no check commands are set · <When at={latest.occurredAt} />{latest.note && <>: <q>{latest.note}</q></>}</p>;
}

/** Each build of this attempt that went on although its checks did not run, latest first: who accepted it, or that nobody was asked. */
function AcceptedUnverified({ item }: { item: StepItem }) {
  const ofType = (type: string) => item.events.filter(event => event.type === type && current(item, event.generation)).sort(latestFirst);
  return <>
    {ofType('VERIFY_ACCEPTED').map(event => <p key={event.sequence} className="factory-note">
      Accepted unverified by {personName(item, event.resolver)} · <When at={event.occurredAt} />
      {event.note && <>: <q>{event.note}</q></>}
    </p>)}
    <SkippedChecks events={ofType('VERIFY_SKIPPED')} />
  </>;
}

/** Where the merge stands (spec §7.10), and the land row's note, which may ask the operator to act after completion. */
function Land({ item }: { item: StepItem }) {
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
function LandCommands({ item }: { item: StepItem }) {
  const commands = item.events.filter(event => LAND_COMMANDS.has(event.type) && current(item, event.generation)).sort(latestFirst);
  return <>{commands.map(event => <p key={event.sequence} className="factory-note">
    {LAND_COMMANDS.get(event.type)} by {personName(item, event.operator)} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

/** What a step has to show: its proof from the current attempt, and what an earlier attempt left behind by name only. */
export default function StepEvidence({ item, phase }: { item: StepItem; phase: JourneyPhase }) {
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

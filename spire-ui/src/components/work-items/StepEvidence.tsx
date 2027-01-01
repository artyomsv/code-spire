import { Link } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { formatEventTime, formatShortTime } from '../../format';
import { actorLabel } from '../actorsApi';
import { closureDeliveries, deliveryOutcome } from './externalClosure';
import { landNote, landProgress, type JourneyPhase } from './workJourney';
import { personName } from './personName';
import { workReason } from './workReasons';
import VerifyResult, { resultReason } from './VerifyResult';
import BuildEvidence from './BuildEvidence';
import DeliveryEvidence from './DeliveryEvidence';
import DraftArtifact from './DraftArtifact';
import { isDecisionOver } from './DecisionReplaced';
import DecisionTexts from './DecisionTexts';
import ReviewFindings from './ReviewFindings';
import LandBlocks from './LandBlocks';
import ReviewFixRounds from './ReviewFixRounds';
import { planApprovalOf } from './approvalOf';
import { boundChecks } from './boundChecks';
import type { Decision } from './useDecision';
import { useDraft } from './useDraft';
import { useItemReview } from './useItemReview';
import { STEPS_BINDING } from './workPreparationApi';

export type StepItem = Pick<WorkItemDetail, 'id' | 'generation' | 'phase' | 'workflowStatus' | 'reason' | 'effectiveModes' | 'profile' | 'appliedLabels' | 'ignoredLabels'
  | 'people' | 'operators' | 'preparation' | 'toolNames' | 'builds' | 'gate' | 'events' | 'progress' | 'land' | 'queue' | 'preparing' | 'pullRequest' | 'pullRequestState' | 'closureDeliveries' | 'pushes' | 'limitStop' | 'pushObservedAfterStop' | 'costs'
  | 'issueKey' | 'trackerUrl' | 'repositoryId' | 'maxRepairs'>;

/** Proof only from this attempt. An entry that does not say its attempt is history, never current proof. */
const current = (item: StepItem, generation: number | undefined) => generation !== undefined && generation === item.generation;

function Intake({ item }: { item: StepItem }) {
  return <>
    <p>{item.appliedLabels.map(label => {
      const person = item.people?.find(candidate => candidate.providerUserId === label.actorId);
      const source = `${label.actorId}, ${label.origin.toLowerCase().split('_').join(' ')}; profile version ${label.profileVersion}`;
      return <span key={label.label}>Label <code>{label.label}</code> added by <span title={source}>{person ? actorLabel(person) : 'an unknown person'}</span>. </span>;
    })}
    <span>{item.profile ? <>Profile <b>{item.profile.name} v{item.profile.version}</b>.</> : 'No profile selected.'}</span></p>
    {item.ignoredLabels.map(label => <p key={label.label} className="factory-note"><code>{label.label}</code> ignored: {workReason(label.reason)}</p>)}
  </>;
}

/** What was registered, by name. The text itself, when the page shows it, says all of this. */
function Prepared({ item, part }: { item: StepItem; part: 'specification' | 'plan' }) {
  const artifact = item.preparation?.[part];
  const shown = useDraft(item).view?.[part];
  if (!artifact || shown?.sha256 === artifact.sha256) return null;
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

interface DecisionsProps {
  item: StepItem;
  phase: string;
  named?: ReturnType<typeof planApprovalOf>;
  /** The open decision is on screen with its answers, so no line says that it waits. */
  isAsked?: boolean;
}

/** Each decision of this attempt, latest first, with who, when and, at land, the head it approved (issue #62). `named` is said elsewhere. */
function Decisions({ item, phase, named = null, isAsked = false }: DecisionsProps) {
  const resolved = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && current(item, event.generation) && event !== named).sort(latestFirst);
  const earlier = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && !current(item, event.generation)).length;
  const open = item.gate?.state === 'OPEN' && item.gate.phase === phase;
  return <>
    {open && !isAsked && <p className="factory-note">Waiting for the {phase} decision.</p>}
    {resolved.map(event => <p key={event.sequence} className="factory-note">
      {phase} decision: {(event.gateState ?? 'recorded').toLowerCase()} by {personName(item, event.resolver)} · <When at={event.occurredAt} />
      {phase === 'land' && event.gateArtifact && <> · head <code>{event.gateArtifact.slice(0, 7)}</code></>}
    </p>)}
    {earlier > 0 && <p className="prov-sub">{earlier === 1 ? '1 decision' : `${earlier} decisions`} from another attempt, in the history below</p>}
  </>;
}

/** The plan's own line names its approval. Apart from {@link Decisions}, so that Land does not read the draft. */
function PlanDecisions({ item }: { item: StepItem }) {
  const plan = useDraft(item).view?.plan;
  return <Decisions item={item} phase="plan" named={plan ? planApprovalOf(item, plan.sha256) : null} />;
}

function Verification({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  if (!execution || !current(item, execution.build.generation)) return null;
  // The line of the skipped checks says this result in full.
  const isSkipped = item.events.some(event => event.type === 'VERIFY_SKIPPED' && current(item, event.generation));
  if (isSkipped && execution.verification?.reason === 'no_checks_declared') return null;
  // The outcome decides the look: a recorded attempt is not a pass (M4).
  return execution.verification
    ? <VerifyResult verification={execution.verification} reason={resultReason(item)} bound={boundChecks(item)} />
    : <p className="factory-note">{execution.verificationAttempt ? 'Verification recorded without a result' : 'Verification not recorded'}</p>;
}

/** Whether the review that let this build go on is recorded; {@link ReviewFindings} links the review itself. */
function ReviewRecorded({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  const { own } = useItemReview(item);
  if (own || !execution?.reviewId || !current(item, execution.build.generation)) return null;
  return <p className="factory-note">Review recorded for this build.</p>;
}

/** Every build of a repository with no check commands skips them, so the lines would only repeat: one says how often. */
function SkippedChecks({ events, repositoryId }: { events: StepItem['events']; repositoryId: string }) {
  const [latest] = events;
  if (!latest) return null;
  const last = formatShortTime(latest.occurredAt);
  return <>
    <p>No check commands were set for this item, so nothing was checked. The factory skipped this step{' '}
      {events.length > 1 ? `${events.length} times, last on ${last}` : `on ${last}`}.{events.length === 1 && latest.note && <> <q>{latest.note}</q></>}</p>
    <p><Link className="work-btn" to={`/settings/repositories?build=${encodeURIComponent(repositoryId)}`}>Set check commands</Link></p>
  </>;
}

/** Each build of this attempt that went on although its checks did not run, latest first: who accepted it, or that nobody was asked. */
function AcceptedUnverified({ item }: { item: StepItem }) {
  const ofType = (type: string) => item.events.filter(event => event.type === type && current(item, event.generation)).sort(latestFirst);
  return <>
    {ofType('VERIFY_ACCEPTED').map(event => <p key={event.sequence} className="factory-note">
      Accepted unverified by {personName(item, event.resolver)} · <When at={event.occurredAt} />
      {event.note && <>: <q>{event.note}</q></>}
    </p>)}
    <SkippedChecks events={ofType('VERIFY_SKIPPED')} repositoryId={item.repositoryId} />
  </>;
}

/** Where the merge stands (spec §7.10), and the land row's note, which may ask the operator to act after completion. */
function Land({ item }: { item: StepItem }) {
  const outcomes = closureDeliveries(item);
  const merges = outcomes.filter(d => d.merged);
  const text = outcomes.length
    ? merges.map(deliveryOutcome).join(' ') || 'All pull requests closed without merging.'
    : landProgress(item);
  const note = landNote(item.land?.note);
  const resolved = item.land?.threadsResolved ?? 0;
  const blocks = !outcomes.length && item.phase === 'land' && item.land?.handedOver ? item.land.blocks : null;
  return <>
    {text && <p className="factory-note">{text}</p>}
    {blocks && <LandBlocks blocks={blocks} />}
    {resolved > 0 && <p className="factory-note">{resolved} review {resolved === 1 ? 'thread' : 'threads'} resolved with this approval</p>}
    {note && <p className="factory-note">{note}</p>}
  </>;
}

const LAND_COMMANDS = new Map([['LAND_STOPPED', 'Land stopped'], ['LAND_RETRY_REQUESTED', 'Land retry requested']]);

function landCommand(event: WorkItemDetail['events'][number]) {
  if (event.operator && event.phase === 'land') {
    if (event.type === 'GATE_OPENED') return 'Land decision recovered';
    if (event.type === 'LAND_HANDED') return 'Land recovery handed over';
  }
  return LAND_COMMANDS.get(event.type);
}

/** Land commands of this attempt, latest first, each with its operator, time and note (issue #66). */
function LandCommands({ item }: { item: StepItem }) {
  const commands = item.events.filter(event => landCommand(event) && current(item, event.generation)).sort(latestFirst);
  return <>{commands.map(event => <p key={event.sequence} className="factory-note">
    {landCommand(event)} by {personName(item, event.operator)} · <When at={event.occurredAt} />
    {event.note && <>: <q>{event.note}</q></>}
  </p>)}</>;
}

/** Its proof from the current attempt, and what an earlier attempt left behind by name only. */
function StepProof({ item, phase }: { item: StepItem; phase: JourneyPhase }) {
  switch (phase) {
    case 'intake': return <Intake item={item} />;
    case 'spec': return <><Prepared item={item} part="specification" /><DraftArtifact item={item} part="spec" /></>;
    case 'plan': return <><Prepared item={item} part="plan" /><DraftArtifact item={item} part="plan" /><PlanDecisions item={item} /></>;
    case 'build': return <BuildEvidence item={item} />;
    case 'land': return <><Land item={item} /><LandCommands item={item} /><Decisions item={item} phase="land" /></>;
    case 'verify': return <><Verification item={item} /><AcceptedUnverified item={item} /></>;
    case 'review': return <><ReviewRecorded item={item} /><ReviewFindings item={item} /><ReviewFixRounds item={item} /></>;
    default: return <DeliveryEvidence item={item} />;
  }
}

interface Props {
  item: StepItem;
  phase: JourneyPhase;
  decision?: Decision;
}

/**
 * What a step has to show. While its texts are being approved, the ones the decision binds stand in place of the
 * reader's form of them: nobody may approve one text and read another.
 */
export default function StepEvidence({ item, phase, decision }: Props) {
  if (decision?.texts.shownIn !== phase) return <StepProof item={item} phase={phase} />;
  // The status box above shows what the checks found, beside the answers to it.
  if (phase === 'verify') return <><DecisionTexts decision={decision} /><AcceptedUnverified item={item} /></>;
  if (phase !== 'spec' && phase !== 'plan') return <><DecisionTexts decision={decision} /><StepProof item={item} phase={phase} /></>;
  // The box draws the checks only while the decision can be answered. After that they stand with the plan.
  const hasChecksInBox = phase === 'plan' && !isDecisionOver(decision) && !decision.settled;
  // Only an administrator is given the texts, so for others the step says why they are missing.
  return <><DecisionTexts decision={decision} hasChecksInBox={hasChecksInBox} />{!decision.isAdmin && <DraftArtifact item={item} part={phase} />}
    {phase === 'plan' && <Decisions item={item} phase="plan" isAsked />}</>;
}

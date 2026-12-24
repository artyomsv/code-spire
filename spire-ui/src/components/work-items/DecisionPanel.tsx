import { Link } from 'react-router';
import { useQuery } from '@tanstack/react-query';
import type { LandThread, WorkItemDetail } from '../../api';
import VerifyResult, { AcceptUnverifiedNote, isAcceptableUnverified, isVerifyResultGate, noChecksOutcome, retryCannotChangeResult } from './VerifyResult';
import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import SidePanel from '../SidePanel';
import { DecisionClosed, DecisionReplaced } from './DecisionReplaced';
import { useDecisionAnswers } from './useDecisionAnswers';
import { useDecisionReads } from './useDecisionReads';
import SettingField from '../SettingField';
import RefusalEvidence from './RefusalEvidence';
import RefusalActions from './RefusalActions';
import DecisionEvidence from './DecisionEvidence';
import * as approvalsApi from './approvalsApi';
import { preparationEvidence, type PreparationEvidence } from './workPreparationApi';
import SpecificationView from './SpecificationView';
import { agentInternetLabel } from './agentInternet';
import PlanView from './PlanView';
import { workDraft } from './workDraftApi';
import { draftVersion, workKeys } from './workQueries';

/** Revisions a person may ask for per phase (§6.5); then only Approve or Reject remain. */
const MAX_REVISIONS = 3;
const DRAFT_NAMES: Record<string, string> = { spec: 'specification', plan: 'plan' };

/** How many revisions are used, and Revise while any are left. The note it sends is the decision note. */
function ReviseLine({ used }: { used: number }) {
  if (used >= MAX_REVISIONS) return <p className="prov-note">All {MAX_REVISIONS} revisions are used. Approve or reject this decision.</p>;
  return <p className="prov-note"><span>{used} of {MAX_REVISIONS} revisions used</span>. Revise sends the decision note to a new run.</p>;
}

const METHOD_WORDS: Record<string, string> = { merge: 'a merge commit', squash: 'a squash merge', rebase: 'a rebase merge' };

/** What the ticket is told after the merge, under the repository's ticket rule. */
function TicketRuleSentence({ rule }: { rule: string }) {
  if (rule === 'close') return <p>Then it comments on the ticket that the work is merged, and closes the ticket where the tracker allows.</p>;
  return <p>Then it comments on the ticket that the work is merged; the ticket keeps its status.</p>;
}

/** The threads approving resolves (artyomsv/code-spire#655): the finding stays open in the review, so the panel says so. */
function LandThreads({ threads }: { threads: LandThread[] | null | undefined }) {
  if (!threads) return <p className="prov-note">The open review threads were not recorded for this decision, so approving resolves none.</p>;
  if (threads.length === 0) return <p className="prov-note">No open review thread will be resolved.</p>;
  return <>
    <p>Approving also replies on {threads.length === 1 ? 'this review thread' : `these ${threads.length} review threads`} and resolves {threads.length === 1 ? 'it' : 'them'} before the merge.
      The findings do not block approval and stay open in the review. A thread stays open if a person replies last, and one that is already resolved on GitHub stays as it is.</p>
    <ul>{threads.map(thread => <li key={thread.ref}><code>{thread.loc}</code> · {thread.severity.toLowerCase()}{thread.document && ', in a document'}</li>)}</ul>
  </>;
}

/** What approving a land decision will do (spec §7.10): the method, the ticket rule, the branch, and the checks when known. */
function LandPreview({ item }: { item: WorkItemDetail }) {
  const land = item.land, pullRequest = item.progress?.execution?.pullRequest;
  const target = pullRequest ? `pull request #${pullRequest.number}` : 'the pull request';
  if (!land) return <section className="decision-sec" aria-label="What land will do">
    <h4>What land will do</h4>
    <p className="prov-note">The land setup was not reported, so the method and the ticket rule are not shown. Approving merges with the repository's saved land setup.</p>
  </section>;
  return <section className="decision-sec" aria-label="What land will do">
    <h4>What land will do</h4>
    <p>Merges {target} with {METHOD_WORDS[land.method] ?? land.method}, then deletes its branch.</p>
    <TicketRuleSentence rule={land.ticketRule} />
    <LandThreads threads={land.threads} />
    {land.checks && <p>Checks when last read: {land.checks.done} of {land.checks.total} checks done
      {land.checks.failed.length > 0 && <> · not passed: {land.checks.failed.map(check => check.name).join(', ')}</>}</p>}
  </section>;
}

interface Props {
  itemId: string;
  /** A ticket title the page already shows; without one the panel shows the title the server keeps on the item. */
  title: string | null;
  onClose: () => void;
  onDecided: (notice: string) => void;
}

/**
 * One open decision, beside the list it came from. It shows what the gate binds — the specification,
 * the step, the tree it starts from, the agent and the limits — before it offers Approve, because an
 * approval is a promise to spend within those limits and the old card showed none of it.
 */
/** What the two answer buttons say, and what is reported after each: a verify result gate asks about a result, not permission. */
interface AnswerWords { yes: string; yesBusy: string; no: string; noBusy: string; done: (approve: boolean, phase: string) => string }
const RESULT_WORDS: AnswerWords = {
  yes: 'Retry build', yesBusy: 'Retrying…', no: 'Stop', noBusy: 'Stopping…',
  done: (approve) => (approve ? 'Retrying the build.' : 'Stopped after verification.'),
};
const PERMISSION_WORDS: AnswerWords = {
  yes: 'Approve', yesBusy: 'Approving…', no: 'Reject', noBusy: 'Rejecting…',
  done: (approve, phase) => (approve ? `Approved the ${phase} decision. The item continues.` : `Rejected the ${phase} decision. The item stops here.`),
};

function headingFor(resultGate: boolean, phase: string | undefined): string {
  if (resultGate) return 'Verification did not pass';
  return phase ? `Approve the ${phase}` : 'Decision';
}

export default function DecisionPanel({ itemId, title: shown, onClose, onDecided }: Props) {
  const { me } = useMe();
  const admin = canAdminister(me);
  const { loaded, apart, reading, itemGate, readFailure, storedTitle } = useDecisionReads(itemId);
  const title = shown ?? storedTitle;

  // The ticket texts are an admin read, loaded beside the decision rather than before it: the session
  // answers after the panel opens, and waiting for it must not blank a decision already on screen.
  const gateKey = loaded?.approval ? `${loaded.approval.gate.id}:${loaded.approval.gate.version}` : null;
  const answers = useDecisionAnswers(itemId, gateKey, onDecided);
  const { note, setNote, answering, answerError } = answers;
  const error = answerError || (readFailure ? String(readFailure) : '');

  const preparation = loaded?.item.preparation ?? null;
  const prepared = preparation ? `${preparation.specification.sha256}:${preparation.plan.sha256}` : null;
  const evidenceWanted = admin && !!gateKey && !!prepared && !itemGate?.refusal;
  const evidenceRead = useQuery({ queryKey: workKeys.evidence(itemId, `${gateKey}:${prepared}`), queryFn: () => preparationEvidence(itemId),
    enabled: evidenceWanted });
  const evidence: { value: PreparationEvidence | null; error: string } = evidenceWanted
    ? { value: evidenceRead.data ?? null, error: evidenceRead.error ? String(evidenceRead.error) : '' } : { value: null, error: '' };

  // A generated item's spec or plan gate binds what the factory wrote, not a prepared task (M4 slice 3, A6).
  const gatePhase = loaded?.approval?.gate.phase;
  const draftPhase = !preparation && (gatePhase === 'spec' || gatePhase === 'plan') && !!loaded?.approval?.gate.artifact;
  const draftWanted = admin && !!gateKey && draftPhase;
  // Keyed as the detail page keys its draft, so both share one read; 'current' when the events show no write yet.
  const draftRead = useQuery({ queryKey: workKeys.draft(itemId, (loaded ? draftVersion(loaded.item) : null) ?? 'current'),
    queryFn: () => workDraft(itemId), enabled: draftWanted });
  const draft = { loaded: draftWanted && (draftRead.isSuccess || draftRead.isError), value: draftWanted ? draftRead.data ?? null : null };

  function decide(approve: boolean) {
    const gate = loaded?.approval?.gate;
    if (gate) void answers.send({ kind: approve, bind: `${gate.id}:${gate.version}`, approve, done: words.done(approve, gate.phase),
      run: key => approvalsApi.answer(gate, key, approve, note) });
  }

  // Revise is a rejection that keeps the item going (decision 8): the note is what the next run is given.
  function reviseDraft() {
    const gate = loaded?.approval?.gate;
    if (gate) void answers.send({ kind: 'revise', bind: `${gate.id}:${gate.version}:revise`, approve: false,
      done: `Asked for a new ${DRAFT_NAMES[gate.phase] ?? gate.phase}. The factory writes it with your note.`,
      run: key => approvalsApi.revise(gate, key, note) });
  }

  // Accept unverified goes on with the build that waits (artyomsv/code-spire#615). The note is required: it is the only
  // record of why a build was delivered without its checks.
  function acceptUnverified() {
    const gate = loaded?.approval?.gate;
    if (gate) void answers.send({ kind: 'accept', bind: `${gate.id}:${gate.version}:accept`, approve: true,
      done: 'Accepted the build unverified. The item continues.', run: key => approvalsApi.acceptUnverified(gate, key, note.trim()) });
  }

  if (answers.closed) return <DecisionClosed error={answerError} checking={reading || answering !== null}
    busy={answering !== null} onClose={onClose} />;
  const replacement = answers.replaced ? loaded?.approval?.gate : null;
  if (replacement) return <DecisionReplaced phase={replacement.phase} title={title} error={answerError} readFailed={!!readFailure}
    reading={reading} busy={answering !== null} onReview={answers.reviewReplacement} onClose={onClose} />;

  const gate = loaded?.approval?.gate;
  // A protected-path refusal has its own answers. The decision is read by its item, so it is found however many are open.
  const refusalGate = gate?.refusal ? gate : null;
  // A verify result gate asks what to do about a result, so its answers are named for what they do (M4).
  const resultGate = !!loaded && isVerifyResultGate(loaded.item);
  const words = resultGate || refusalGate ? RESULT_WORDS : PERMISSION_WORDS;
  const answeringNow = answering !== null;
  // Approving a plan is a promise to build what the panel shows, so Approve waits until the texts on
  // screen were read against the very binding the decision stores. A land decision binds a commit,
  // not these texts, so it does not wait for them. Rejecting needs no evidence and stays available.
  const needsTexts = !refusalGate && !!preparation && !!gate && gate.phase !== 'land';
  // The decision and the item are read separately. A decision that binds a preparation the item no
  // longer has cannot be matched to any texts, so it is not approvable either.
  const written = !draftPhase ? null : gatePhase === 'plan' ? draft.value?.plan ?? null : draft.value?.specification ?? null;
  const draftName = DRAFT_NAMES[gatePhase ?? ''] ?? 'specification';
  const draftBound = !!written && written.sha256 === gate?.artifact;
  const draftChanged = !!written && !draftBound;
  const orphaned = !refusalGate && !preparation && !!gate && gate.phase !== 'land' && gate.artifact !== null && (!draftPhase || draft.loaded && !written);
  const readable = !!evidence.value && !evidence.value.reason;
  const reported = evidence.value?.binding;
  const unreported = needsTexts && readable && reported === undefined;
  const mismatched = needsTexts && readable && reported !== undefined && reported !== gate?.artifact;
  const bound = !orphaned && (!draftPhase || draftBound) && (!needsTexts || readable && reported !== undefined && reported === gate?.artifact);
  const revisionsUsed = gatePhase === 'plan' ? draft.value?.revisions.plan ?? 0 : draft.value?.revisions.specification ?? 0;
  const revisable = admin && draftBound && revisionsUsed < MAX_REVISIONS;
  const heading = refusalGate ? 'Push refused' : headingFor(resultGate, gate?.phase);
  const verification = loaded?.item.progress?.execution?.verification;
  const acceptable = admin && !!loaded && isAcceptableUnverified(loaded.item);
  // With no check commands a new build is unverified again, so Retry build would only spend a run.
  const retryOffered = !refusalGate && !(resultGate && retryCannotChangeResult(verification));
  const subtitle = !loaded ? undefined : title ? `${title} · ${loaded.item.issueKey} · ${loaded.item.repository}` : `${loaded.item.issueKey} · ${loaded.item.repository}`;
  return <SidePanel title={heading} subtitle={subtitle} busy={answering !== null} onClose={onClose} wide
    actions={<>
      {/* The footer sits outside the panel's fieldset, so the lock is repeated here. */}
      {admin && refusalGate && loaded && <RefusalActions gate={refusalGate} item={loaded.item} note={note} answering={answering} send={answers.send} />}
      {admin && gate && retryOffered && <button className="btn" type="button" disabled={answeringNow || !bound} onClick={() => decide(true)}>{answering === true ? words.yesBusy : words.yes}</button>}
      {acceptable && gate && <button className={retryOffered ? 'btn-ghost' : 'btn'} type="button" disabled={answeringNow || !note.trim()} onClick={acceptUnverified}>{answering === 'accept' ? 'Accepting…' : 'Accept unverified'}</button>}
      {revisable && <button className="btn-ghost" type="button" disabled={answeringNow || !note.trim()} onClick={reviseDraft}>{answering === 'revise' ? 'Revising…' : 'Revise with a note'}</button>}
      {admin && gate && !refusalGate && <button className="btn-ghost danger" type="button" disabled={answeringNow} onClick={() => decide(false)}>{answering === false ? words.noBusy : words.no}</button>}
      <button className="btn-ghost" type="button" disabled={answeringNow} onClick={onClose}>{gate ? 'Cancel' : 'Close'}</button>
    </>}>
    {!loaded && !error && !apart && <p className="prov-note" role="status" aria-busy="true">Loading the decision…</p>}
    {apart && <p className="prov-note" role="status" aria-busy={reading}>The decision and the item were read at different moments and name
      different gates, so no answer is offered. {reading ? 'Reading both again…' : 'Close the panel and open it again.'}</p>}
    {loaded && !gate && <p className="prov-note">This item has no open decision. <Link to={`/work-items/${encodeURIComponent(itemId)}`}>View the item and its available actions</Link>.</p>}
    {loaded && gate && <>
      {resultGate && verification && <section className="decision-sec" aria-label="What the checks found">
        <h4>What the checks found</h4><VerifyResult verification={verification} />
        {admin && retryOffered && verification.reason === 'runtime_quota_full' && <p className="prov-note">Make room in the run namespace first, then press Retry build.</p>}</section>}
      {draftBound && written && <section className="decision-sec" aria-label="What you approve">
        <h4>What you approve</h4>
        {draft.value?.setupChanged && <p className="prov-error" role="alert">The build setup of this repository was saved after the factory began to write this {draftName}. Approving it starts no build: answer this decision, then readmit the item to have it written again.</p>}
        {gatePhase === 'plan' && draft.value?.plan ? <PlanView plan={draft.value.plan} {...(draft.value.setupChanged ? {} : { internet: agentInternetLabel(draft.value.agentInternet), agentImage: draft.value.toolchain,
          noChecks: draft.value.checksDeclared === false ? noChecksOutcome(loaded.item.effectiveModes) : undefined })} />
          : <SpecificationView specification={written} ticketLink={draft.value?.ticketLink ?? loaded.item.trackerUrl} />}
        {admin && <ReviseLine used={revisionsUsed} />}</section>}
      {draftChanged && <p className="prov-error" role="alert">The {draftName} changed after this decision was opened, so it is not what this decision binds. Approve is not offered; answering only closes this decision.</p>}
      {refusalGate ? <RefusalEvidence item={loaded.item} /> : <DecisionEvidence item={loaded.item} approval={loaded.approval!} evidence={mismatched || unreported ? null : evidence.value} evidenceError={evidence.error} />}
      {gate.phase === 'land' && <LandPreview item={loaded.item} />}
      {mismatched && <p className="prov-error" role="alert">The prepared task changed after this decision was opened, so these tickets are not what it binds. Approve is not offered; answering only closes this decision.</p>}
      {orphaned && <p className="prov-error" role="alert">This decision binds a prepared task the item no longer has. Approve is not offered; answering only closes this decision.</p>}
      {unreported && <p className="prov-error" role="alert">The server does not say which prepared version these tickets belong to, so Approve is not offered. Update the orchestrator to the version this dashboard expects.</p>}
      {admin && needsTexts && !evidence.value && !evidence.error && <p className="prov-note" role="status">Reading the tickets. Approve is offered once they are on screen.</p>}
      {acceptable && <AcceptUnverifiedNote />}
      {admin ? <SettingField label="Decision note" scope="approval" hint={acceptable ? 'Required to accept unverified, optional otherwise. Recorded with the decision and shown in the item\'s history.' : "Optional. Recorded with the decision and shown in the item's history."}>
        <textarea aria-label="Decision note" value={note} onChange={event => setNote(event.target.value)} placeholder={refusalGate ? 'Why you chose this action' : 'Why you approve or reject'} /></SettingField>
        : <p className="prov-note">Only an administrator can answer this decision.</p>}
      {answering !== null && <p className="prov-note" role="status">Recording your decision. The panel unlocks when the server answers.</p>}
    </>}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </SidePanel>;
}

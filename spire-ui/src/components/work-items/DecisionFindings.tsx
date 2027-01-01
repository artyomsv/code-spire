import { Link } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { boundChecks } from './boundChecks';
import LandThreads from './LandThreads';
import RefusalEvidence from './RefusalEvidence';
import type { DecisionProps } from './useDecision';
import VerifyResult, { AcceptUnverifiedNote, resultReason } from './VerifyResult';

const METHOD_WORDS: Record<string, string> = { merge: 'a merge commit', squash: 'a squash merge', rebase: 'a rebase merge' };

/** What the ticket is told after the merge, under the repository's ticket rule. */
function TicketRuleSentence({ rule }: { rule: string }) {
  if (rule === 'close') return <p>Then it comments on the ticket that the work is merged, and closes the ticket where the tracker allows.</p>;
  return <p>Then it comments on the ticket that the work is merged; the ticket keeps its status.</p>;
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

/** What the checks found, and what a person can do about it first. */
function CheckResult({ decision }: DecisionProps) {
  const { item, isAdmin, isApproveOffered } = decision;
  const verification = item?.progress?.execution?.verification;
  if (!item || !verification) return null;
  return <section className="decision-sec" aria-label="What the checks found">
    <h4>What the checks found</h4><VerifyResult verification={verification} reason={resultReason(item)} bound={boundChecks(item)} />
    {isAdmin && isApproveOffered && verification.reason === 'runtime_quota_full' && <p className="prov-note">Make room in the run namespace first, then press Retry build.</p>}
    {isAdmin && verification.reason === 'check_image_unavailable' && <p className="prov-note">If the images go to a registry: <Link to="/settings/image-registries">Open Image registries</Link> and press Test. If a run worker is of an older version: update it. Then press Retry build.</p>}
  </section>;
}

/** What a decision is about when it is not a text: the checks, a refused push or a merge. */
export default function DecisionFindings({ decision }: DecisionProps) {
  const { item, gate, isResult, isRefusal, isAcceptOffered } = decision;
  if (!item || !gate) return null;
  return <>
    {isResult && <CheckResult decision={decision} />}
    {isRefusal && <RefusalEvidence item={item} />}
    {gate.phase === 'land' && !decision.needsLandRefresh && <LandPreview item={item} />}
    {isAcceptOffered && <AcceptUnverifiedNote />}
  </>;
}

/** Why Approve is not offered for the texts on screen. */
export function DecisionProblems({ decision: { isAdmin, gate, texts } }: DecisionProps) {
  const { isChanged, isMismatched, isOrphaned, isUnreported, reading, draftError } = texts.problems;
  if (!gate) return null;
  return <>
    {isChanged && <p className="prov-error" role="alert">The {texts.draftName} changed after this decision was opened, so it is not what this decision binds. Approve is not offered; answering only closes this decision.</p>}
    {isMismatched && <p className="prov-error" role="alert">The prepared task changed after this decision was opened, so these tickets are not what it binds. Approve is not offered; answering only closes this decision.</p>}
    {isOrphaned && <p className="prov-error" role="alert">This decision binds a prepared task the item no longer has. Approve is not offered; answering only closes this decision.</p>}
    {isUnreported && <p className="prov-error" role="alert">The server does not say which prepared version these tickets belong to, so Approve is not offered. Update the orchestrator to the version this dashboard expects.</p>}
    {draftError && <p className="prov-error" role="alert">The {texts.draftName} could not be read, so Approve is not offered yet: {draftError}{' '}
      <button className="text-btn" type="button" onClick={texts.rereadDraft}>Read it again</button></p>}
    {isAdmin && reading && <p className="prov-note" role="status">Reading the {reading}. Approve is offered once the text is on screen.</p>}
  </>;
}

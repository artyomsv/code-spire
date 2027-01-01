import type { WorkItemDetail } from '../../api';
import FactoryDocument, { SourceToggle } from './FactoryDocument';
import PlanView, { PlanWarnings } from './PlanView';
import SpecificationView from './SpecificationView';
import WritingCost from './WritingCost';
import DecisionChecks from './DecisionChecks';
import { shownTools } from '../repositories/factory/checks/toolRules';
import { boundChecks } from './boundChecks';
import { harnessLabel } from '../harnessLabels';
import { agentInternetLabel } from './agentInternet';
import type { Decision, DecisionProps } from './useDecision';
import { noChecksOutcome } from './VerifyResult';
import { workReason, workRefusal } from './workReasons';
import { STEPS_BINDING, type Artifact } from './workPreparationApi';

/**
 * Where an approved text lives. A STORED artifact is not another ticket: it is the snapshot this
 * deployment composed from the ticket it links to, and an edit to that ticket does not change it.
 */
function ArtifactRef({ artifact }: { artifact: Artifact }) {
  if (artifact.origin !== 'STORED') return <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a>;
  return <>composed from <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a></>;
}

type Preparation = NonNullable<WorkItemDetail['preparation']>;

function PreparedFacts({ preparation }: { preparation: Preparation }) {
  return <dl className="panel-grid decision-facts">
    <div><dt>Specification</dt><dd className="v"><ArtifactRef artifact={preparation.specification} /></dd></div>
    <div><dt>Starts from</dt><dd className="v mono">{preparation.baseBranch} @ {preparation.baseCommit.slice(0, 7)}</dd></div>
    <div><dt>Agent</dt><dd className="v">{harnessLabel(preparation.harness)} · {preparation.model}</dd></div>
    {preparation.toolchain && <div><dt>Agent image</dt><dd className="v">{preparation.toolchain}</dd></div>}
    <div><dt>Plan</dt><dd className="v"><ArtifactRef artifact={preparation.plan} /> {preparation.bindingVersion !== STEPS_BINDING && '· one step'}</dd></div>
    <div><dt>Pays with</dt><dd className="v">{preparation.payWith === 'SUBSCRIPTION' ? 'a subscription seat' : 'an API key'}</dd></div>
    <div><dt>Agent may open</dt><dd className="v">{agentInternetLabel(preparation.agentInternet)}</dd></div>
    {!preparation.verifyCommands?.length && <div><dt>Checks</dt><dd className="v mono">none</dd></div>}
  </dl>;
}

/** A prepared task: what a build of it is given. A ticket that moved since is named and not shown, so its text never reads as approved. */
function PreparedTexts({ decision, preparation }: { decision: Decision; preparation: Preparation }) {
  const { value: evidence, error } = decision.texts.evidence;
  const isPlan = decision.gate?.phase === 'plan';
  const steps = isPlan && evidence?.steps?.length ? evidence.steps : null;
  // The server gives the first instruction only, which is the whole plan of a one-step task and nothing else.
  const isStepped = !isPlan && preparation.bindingVersion === STEPS_BINDING;
  return <>
    {error && <p className="prov-error" role="alert">The tickets could not be read: {error}</p>}
    {!decision.isAdmin && <p className="factory-note">Only an administrator can read the texts of the tickets here.</p>}
    {evidence?.reason && <p className="prov-error" role="alert">{workRefusal(evidence.reason, evidence.detail)}</p>}
    <PreparedFacts preparation={preparation} />
    {/* A result names its checks itself. */}
    {!decision.isResult && <DecisionChecks checks={boundChecks({ preparation, toolNames: decision.item?.toolNames })}
      toolsNote="Your approval covers the exact tools. A later app update does not change them for this ticket." />}
    {evidence?.specification && <>
      <p className="prov-sub">Specification — the ticket text, as it was prepared</p>
      <SourceToggle text={evidence.specification} label="Specification text" isDecision><FactoryDocument text={evidence.specification} isDecision /></SourceToggle></>}
    {steps && <PlanView plan={{ sha256: preparation.plan.sha256, steps, operatorActions: evidence?.operatorActions, review: evidence?.review }} />}
    {!steps && isPlan && evidence?.review && <PlanWarnings review={evidence.review} />}
    {isStepped && <p className="prov-note">The build follows the plan. The Plan step of the item page shows every step and where the build is.</p>}
    {!steps && !isStepped && evidence?.instruction && <>
      <p className="prov-sub">Plan — the one step the build runs</p>
      <blockquote className="decision-quote step" aria-label="The step the build runs">{evidence.instruction}</blockquote></>}
  </>;
}

/** What the factory wrote. A setup saved since is not what the text was made for, so none of its settings are shown. */
function WrittenTexts({ decision, item }: { decision: Decision; item: WorkItemDetail }) {
  const { view, written, draftName } = decision.texts;
  if (!view || !written) return null;
  const setup = view.setupChanged ? {} : { internet: agentInternetLabel(view.agentInternet), agentImage: view.toolchain,
    checks: view.checks?.map(({ command, tools }) => ({ command, tools: shownTools(tools, view.toolNames) })), isToolsRefused: !!view.toolsRefusal,
    noChecks: view.checksDeclared === false ? noChecksOutcome(item.effectiveModes) : undefined };
  return <>
    {view.setupChanged && <p className="prov-error" role="alert">The build setup of this repository was saved after the factory began to write this {draftName}. Approving it starts no build: answer this decision, then readmit the item to have it written again.</p>}
    {!view.setupChanged && view.toolsRefusal && <p className="prov-error" role="alert">{workReason(view.toolsRefusal)} Approving this {draftName} starts no build. After you save the build setup, readmit the item to have it written again.</p>}
    {decision.gate?.phase === 'plan' && view.plan
      ? <PlanView plan={view.plan} cost={<WritingCost item={item} kind="PLAN" />} {...setup} />
      : <SpecificationView specification={written} ticketLink={view.ticketLink ?? item.trackerUrl} isDecision cost={<WritingCost item={item} kind="SPEC" />} />}
  </>;
}

/** The texts an open decision binds, as they are stored: the ones {@link useDecision} checked, so no others can be approved. */
export default function DecisionTexts({ decision }: DecisionProps) {
  const { item, texts } = decision;
  if (!item || texts.shownIn === null) return null;
  return <section className="decision-sec" aria-label="What you approve">
    {item.preparation ? <PreparedTexts decision={decision} preparation={item.preparation} /> : <WrittenTexts decision={decision} item={item} />}
  </section>;
}

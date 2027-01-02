import type { WorkItemDetail } from '../../api';
import { shownTools } from '../repositories/factory/checks/toolRules';
import DecisionChecks from './DecisionChecks';
import { boundChecks } from './boundChecks';
import type { Decision, DecisionProps } from './useDecision';
import { noChecksOutcome } from './VerifyResult';
import { workReason } from './workReasons';

const PREPARED_TOOLS_NOTE = 'Your approval covers the exact tools. A later app update does not change them for this ticket.';
const WRITTEN_TOOLS_NOTE = 'Approval locks in the tools supplied by the app version running when your approval is registered. An app update while this page is open can change which versions you get.';

/** Why an approval of this text starts no build, when this version refuses the tools of a check. */
export function ToolsRefusal({ view, draftName }: Pick<Decision['texts'], 'view' | 'draftName'>) {
  if (!view?.toolsRefusal || view.setupChanged) return null;
  return <p className="prov-error" role="alert">{workReason(view.toolsRefusal)} Approving this {draftName} starts no build. After you save the build setup, readmit the item to have it written again.</p>;
}

/** A plan that is not registered yet has the checks of the build setup. One that was saved since is not what the plan was made for. */
function WrittenPlanChecks({ decision, item }: { decision: Decision; item: WorkItemDetail }) {
  const { view, written, draftName } = decision.texts;
  if (!view || !written || view.setupChanged) return null;
  return <>
    <ToolsRefusal view={view} draftName={draftName} />
    <DecisionChecks checks={(view.checks ?? []).map(({ command, tools }) => ({ command, tools: shownTools(tools, view.toolNames) }))}
      note="These are the checks of the build setup now." toolsNote={view.toolsRefusal ? undefined : WRITTEN_TOOLS_NOTE} />
    {view.checksDeclared === false && <p className="prov-note">No check commands are set for this repository. {noChecksOutcome(item.effectiveModes)}</p>}
  </>;
}

/**
 * The checks that an answer lets run, and what is to say about them. On the item page a plan decision has them beside its
 * answers ({@link DecisionBox}); everywhere else they are with the texts ({@link DecisionTexts}). A result names its checks itself.
 */
export default function ApprovedChecks({ decision }: DecisionProps) {
  const { item, gate, texts } = decision;
  if (!item || texts.shownIn === null || decision.isResult) return null;
  if (item.preparation) return <DecisionChecks checks={boundChecks(item)} toolsNote={PREPARED_TOOLS_NOTE} />;
  return gate?.phase === 'plan' ? <WrittenPlanChecks decision={decision} item={item} /> : null;
}

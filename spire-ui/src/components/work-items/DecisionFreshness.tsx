import type { Decision, DecisionProps } from './useDecision';
import { workReason } from './workReasons';

function nextAction({ needsLandRefresh, isAdmin, isRefusal, isResult }: Decision) {
  if (needsLandRefresh) return (isAdmin ? 'Request a new land decision.' : 'Ask an administrator to request a new land decision.')
    + ' The factory checks the reviewed commit again. If the rules prevent land, the item waits for Retry land or Stop land. This request cannot approve or merge.';
  if (isRefusal) return 'If the change still applies, the factory reopens the refusal when you answer. Review the new decision separately.';
  if (isResult) return 'If the change still applies, continuing can open a new decision while the build is held. Otherwise the item may stop. Review any replacement separately.';
  return 'If the change still applies, approving closes this decision and stops the item. Review the current rules before deciding whether to readmit it.';
}

export default function DecisionFreshness({ decision }: DecisionProps) {
  const { changes, incomplete, reading, answering, recheck } = decision;
  if (!changes.length && !incomplete) return null;
  return <div className="prov-error" role="alert">
    {changes.map(reason => <p key={reason}>{reason === 'authority_changed_requires_new_decision'
      ? 'The source account or approval permissions changed after this decision opened.' : workReason(reason)}</p>)}
    {changes.length > 0 && <p>{nextAction(decision)}</p>}
    {incomplete && <p>Some evidence could not be checked. The server checks again when you answer.</p>}
    <button className="btn-ghost" type="button" disabled={reading || answering !== null} onClick={recheck}>Check decision again</button>
  </div>;
}

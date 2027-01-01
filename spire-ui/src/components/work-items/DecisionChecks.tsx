import type { CheckWithTools } from '../repositories/factory/checks/toolRules';
import ToolChips from '../repositories/factory/checks/ToolChips';

interface Props {
  checks: CheckWithTools[];
  note?: string;
  /** What the approval means for the tools; said only when a check has some. Left out when they are refused. */
  toolsNote?: string;
}

/** The checks that an approval lets run, each with what it runs in. */
export default function DecisionChecks({ checks, note, toolsNote }: Props) {
  if (checks.length === 0) return null;
  const notes = [note, checks.some(check => check.tools.length > 0) && toolsNote].filter(Boolean).join(' ');
  return <div className="decision-checks">
    <p className="prov-sub">Checks — they run after each plan step</p>
    <table className="step-table check-table" aria-label="Checks">
      <thead><tr><th>Check</th><th>Tools</th></tr></thead>
      <tbody>{checks.map((check, index) => <tr key={index}>
        <td><code>{check.command}</code></td><td><ToolChips tools={check.tools} /></td></tr>)}</tbody>
    </table>
    {notes && <p className="prov-note">{notes}</p>}
  </div>;
}

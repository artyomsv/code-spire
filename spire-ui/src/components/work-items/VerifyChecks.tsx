import { useState } from 'react';
import { Check, ChevronDown, ChevronRight, CircleHelp, Minus, X } from 'lucide-react';
import type { CheckWithTools } from '../repositories/factory/checks/toolRules';
import ToolChips from '../repositories/factory/checks/ToolChips';
import SoftPill, { type PillTone } from './SoftPill';
import { verifyRows, type VerifyRow } from './verifyRows';
import type { WorkVerification } from './workPreparationApi';

const ICONS: Partial<Record<PillTone, typeof Check>> = { good: Check, crit: X, warn: CircleHelp, muted: Minus };

function Result({ row: { check, result } }: { row: VerifyRow }) {
  const Icon = ICONS[result.tone];
  return <span className="check-result"><SoftPill tone={result.tone} icon={Icon && <Icon size={13} aria-hidden="true" />}>{result.words}</SoftPill>
    {check && (check.exitCode !== null || check.wallMillis > 0) && <span className="mono">{check.exitCode !== null && `exit ${check.exitCode} · `}{(check.wallMillis / 1000).toFixed(1)} s</span>}</span>;
}

/** Each check of a verify: its tools, its result, and its output when it is opened. The output of a failed check is open at once. */
export default function VerifyChecks({ verification, bound }: { verification: WorkVerification; bound: CheckWithTools[] }) {
  const rows = verifyRows(verification, bound);
  const [open, setOpen] = useState<number>(() => rows.findIndex(row => row.result.tone === 'crit'));
  if (rows.length === 0) return null;
  const hasTools = rows.some(row => row.tools !== null);
  return <table className="step-table check-table" aria-label="Checks">
    <thead><tr><th>Check</th>{hasTools && <th>Tools</th>}<th>Result</th></tr></thead>
    <tbody>{rows.map((row, index) => <tr key={index}>
      <td>{row.check ? <button className="ctx-item-head" type="button" aria-expanded={open === index} onClick={() => setOpen(open === index ? -1 : index)}>
        {open === index ? <ChevronDown size={14} aria-hidden="true" /> : <ChevronRight size={14} aria-hidden="true" />}<code>{row.command}</code></button>
        : <code>{row.command}</code>}
        {open === index && row.check && <pre className="ctx-detail">{row.check.outputTail || '(no output)'}</pre>}</td>
      {row.tools !== null && <td><ToolChips tools={row.tools} /></td>}
      <td><Result row={row} /></td></tr>)}</tbody>
  </table>;
}

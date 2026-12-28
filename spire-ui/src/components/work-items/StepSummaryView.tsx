import type { ReactNode } from 'react';
import { Check, TriangleAlert, X } from 'lucide-react';
import ShortText from './ShortText';
import type { StepSummary } from './workPreparationApi';

interface Section {
  key: keyof StepSummary;
  label: string;
  icon: ReactNode;
  /** Colours the icon; without it the icon is grey. */
  className?: string;
}

/** What was not as planned comes first: it is what a reader of a finished step looks for. */
const SECTIONS: Section[] = [
  { key: 'deviations', className: 'deviations', label: 'Not as planned', icon: <TriangleAlert size={14} aria-hidden="true" /> },
  { key: 'decisions', className: 'decisions', label: 'Decided', icon: <Check size={14} aria-hidden="true" /> },
  { key: 'alternativesRejected', label: 'Rejected', icon: <X size={14} aria-hidden="true" /> },
];

export const recordedNothing = (summary: StepSummary) => SECTIONS.every(section => summary[section.key].length === 0);

/** The agent's words, rendered as text only: a summary is agent-written and may hold markup. */
export default function StepSummaryView({ summary }: { summary: StepSummary }) {
  return <div className="step-summary">
    {SECTIONS.filter(section => summary[section.key].length > 0).map(({ key, label, icon, className }) => <section key={key} className={className}>
      <h5>{label} <span>{summary[key].length}</span></h5>
      <ul>{summary[key].map((item, index) => <li key={index}>{icon}<span><ShortText text={item} /></span></li>)}</ul>
    </section>)}
  </div>;
}

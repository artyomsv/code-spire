import type { StepSummary } from './workPreparationApi';

/** What was not as planned comes first: it is what a reader of a finished step looks for. */
const SECTIONS: { key: keyof StepSummary; label: string }[] = [
  { key: 'deviations', label: 'Not as planned' },
  { key: 'decisions', label: 'Decided' },
  { key: 'alternativesRejected', label: 'Rejected' },
];

export const recordedNothing = (summary: StepSummary) => SECTIONS.every(section => summary[section.key].length === 0);

/** The agent's words, rendered as text only: a summary is agent-written and may hold markup. */
export default function StepSummaryView({ summary }: { summary: StepSummary }) {
  return <dl className="step-summary">
    {SECTIONS.filter(section => summary[section.key].length > 0).map(section => <div key={section.key}>
      <dt>{section.label}</dt>
      {summary[section.key].map((item, index) => <dd key={index}>{item}</dd>)}
    </div>)}
  </dl>;
}

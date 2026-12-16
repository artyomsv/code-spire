import type { ReviewSummary } from '../api';
import { payerWords } from '../costDisplay';
import { providerLabel } from '../render';
import { statusWords } from './checkCounts';
import { prStateLabel, providerName, RESPONDING_LABEL } from './ReviewIcons';
import { findingsSummary, pipelineSummary } from './ReviewRowCells';

/**
 * The words a list row's marks dropped, in row order: the status, a reply in progress, the pull request's state, the
 * forge, the pipeline's state and the findings breakdown, in the same words the marks give on hover. A review paid both
 * ways adds what its two prices are (`payerWords`); only their tooltips count the calls that have no price.
 */
export function rowSummaryParts(r: ReviewSummary): string[] {
  const parts = [statusWords(r)];
  if (r.answering) parts.push(RESPONDING_LABEL);
  parts.push(prStateLabel(r.prState));
  const forge = providerName(providerLabel(r));
  if (forge) parts.push(forge);
  parts.push(`Pipeline: ${pipelineSummary(r.status, r.stage)}`);
  const findings = findingsSummary(r);
  if (findings) parts.push(findings);
  return [...parts, ...payerWords(r)];
}

interface Props {
  review: ReviewSummary;
}

/**
 * One line under a list row, shown only while the row has keyboard focus (`.row:focus-visible .row-focus-summary`
 * in index.css): a sighted keyboard user cannot hover the marks, and the row, not each mark, is the tab stop. Hidden
 * from assistive technology, because the row's accessible name already carries the same words.
 */
export default function RowFocusSummary({ review }: Props) {
  return (
    <div className="row-focus-summary" aria-hidden="true">
      {rowSummaryParts(review).join(' · ')}
    </div>
  );
}

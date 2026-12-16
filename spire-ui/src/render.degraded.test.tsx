import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { findCell } from './components/ReviewRowCells';
import { findingsCard, outcomeBadge } from './render';
import type { ReviewDetail } from './api';

/**
 * A run the model produced nothing usable for reports zero findings — and zero findings is exactly
 * what a clean review reports. On this screen the two were byte-identical, which is where the
 * symptom was actually observed: a paid review that reviewed nothing rendered as done, green, with
 * a `0`. An attention row and a detail-page note do not fix the surface being looked at.
 *
 * <p>Same class as the `refused` incident: a new backend state the list's own types could not see,
 * defaulting into the success rendering.
 */
describe('a degraded review is distinguishable on the list', () => {
  it('shows no finding count at all, the way a failed run does', () => {
    // A count for a review that produced nothing is not a count. The outcome badge carries the
    // state instead, exactly as it does for failed, cancelled and refused.
    render(<>{findCell({ status: 'completed', findings: 0, degraded: true })}</>);
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(screen.queryByText('0')).not.toBeInTheDocument();
  });

  it('replaces the outcome badge, which would otherwise claim the review passed', () => {
    // The most prominent cell on the row. Zero findings is what a clean pass writes too, so this
    // badge asserted "Passed" about a review that never happened.
    render(<>{outcomeBadge('completed', 0, 0, true)}</>);
    expect(screen.getByText('No result')).toBeInTheDocument();
    expect(screen.queryByText('Passed')).not.toBeInTheDocument();
  });

  it('warns rather than alarms', () => {
    // Nothing is broken and no outage is in progress — the run needs re-running. `--crit` would
    // read as an incident, `--muted` as nothing to do.
    const { container } = render(<>{outcomeBadge('completed', 0, 0, true)}</>);
    expect(container.querySelector('.pill--warn')).not.toBeNull();
    expect(container.querySelector('.pill--crit')).toBeNull();
  });

  it('leaves an ordinary clean review passing, with its zero', () => {
    // The discriminator. Without it every completed review would be relabelled.
    render(<>{findCell({ status: 'completed', findings: 0, degraded: false })}{outcomeBadge('completed', 0, 0, false)}</>);
    expect(screen.getByText('0')).toBeInTheDocument();
    expect(screen.getByText('Passed')).toBeInTheDocument();
  });

  it('still shows a real finding count when the run was not degraded', () => {
    render(<>{findCell({ status: 'completed', findings: 3, degraded: false })}</>);
    expect(screen.getByText('3')).toBeInTheDocument();
  });

});

/**
 * The detail page, which the list-row work did not reach — the same gap the `refused` incident had.
 *
 * <p>`STATUS_EXPLANATIONS` is keyed by status, so it structurally cannot see a condition that is not
 * one. A degraded run is `completed`, so it fell past that branch to the empty-findings rendering and
 * told the operator the diff was reviewed and clean. The note — the only place the actionable text
 * appears anywhere in the UI — lives inside that branch, so it was written, stored, sent over the
 * wire and shown nowhere.
 */
describe('a degraded review on the detail page', () => {
  const detail = (over: Partial<ReviewDetail> = {}): ReviewDetail =>
    ({
      status: 'completed',
      degraded: true,
      note: 'The model returned no usable review — TEST note.',
      findingsList: [],
      reconciliation: [],
      openFindings: 0,
      openBlockers: 0,
      openBlocking: 0,
      blockApprovalAt: 'BLOCKER',
      errorDetail: null,
      ...over,
    }) as ReviewDetail;

  it('explains itself instead of claiming the diff was clean', () => {
    render(<>{findingsCard(detail())}</>);
    expect(screen.getByText('Why there is no result')).toBeInTheDocument();
    // Asserted explicitly: a test that only looked for the new heading would pass with the "clean"
    // claim still rendered beside it.
    expect(screen.queryByText(/clean/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/No issues found/i)).not.toBeInTheDocument();
  });

  it('renders the note, which appears nowhere else in the UI', () => {
    render(<>{findingsCard(detail())}</>);
    expect(screen.getByText(/TEST note/)).toBeInTheDocument();
  });

  it('says so rather than showing an empty card when no note was recorded', () => {
    render(<>{findingsCard(detail({ note: null }))}</>);
    expect(screen.getByText(/No explanation was recorded/)).toBeInTheDocument();
  });

  it('leaves an ordinary clean review saying it is clean', () => {
    // The discriminator: without it every completed review would claim it produced no result.
    render(<>{findingsCard(detail({ degraded: false }))}</>);
    expect(screen.queryByText('Why there is no result')).not.toBeInTheDocument();
  });
});

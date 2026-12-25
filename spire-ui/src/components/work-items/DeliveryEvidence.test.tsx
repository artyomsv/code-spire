import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it } from 'vitest';
import DeliveryEvidence from './DeliveryEvidence';
import WorkItemSteps from './WorkItemSteps';
import { queryWrapper } from '../../test/queryWrapper';

afterEach(cleanup);

type Item = Parameters<typeof DeliveryEvidence>[0]['item'];
const WAIT = 'The build store that has this build gives no answer. Delivery goes on when it answers.';
const itemWith = (generation: number, deliveryReason: string | null): Item => ({ generation: 2,
  builds: [{ attemptId: 'TEST-attempt', state: 'sent', runId: 'TEST-run', reason: null, generation, deliveryReason }] });

it('says that the build store gives no answer', () => {
  render(<DeliveryEvidence item={itemWith(2, 'build_store_unavailable')} />);
  expect(screen.getByText(WAIT)).toBeInTheDocument();
});

it('does not blame the build store when the publisher was not ready', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(2, 'publisher_not_ready')} />);
  expect(container).toHaveTextContent('could not make the publisher of this build ready');
  expect(container).not.toHaveTextContent('build store');
});

it('says nothing about the delivery of an earlier attempt', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(1, 'build_store_unavailable')} />);
  expect(container).toBeEmptyDOMElement();
});

it('says nothing when no delivery waits', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(2, null)} />);
  expect(container).toBeEmptyDOMElement();
});

it('is what the Deliver step of the journey shows', () => {
  const item: Parameters<typeof WorkItemSteps>[0]['item'] = { ...itemWith(2, 'build_store_unavailable'), id: 'TEST-item', phase: 'deliver',
    workflowStatus: 'active', reason: 'phase_started', effectiveModes: { DELIVER: 'draft_pr' }, profile: null, appliedLabels: [], ignoredLabels: [],
    people: [], gate: null, events: [] };
  render(<MemoryRouter><WorkItemSteps item={item} current={null} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(within(screen.getByRole('listitem', { name: 'Step 6: Deliver' })).getByText(WAIT)).toBeInTheDocument();
});

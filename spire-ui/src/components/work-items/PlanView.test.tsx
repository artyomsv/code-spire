import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import PlanView from './PlanView';
import type { WrittenPlan } from './workDraftApi';

const DIGEST = 'c'.repeat(64);
const plan = (title: string): WrittenPlan => ({
  text: '{"schemaVersion":2}', sha256: DIGEST, comment: null,
  steps: [
    { id: 'TEST-s1', title, instruction: 'TEST-instruction-1', doneWhen: 'TEST-done-1' },
    { id: 'TEST-s2', title: 'TEST-step-2', instruction: 'TEST-instruction-2', doneWhen: 'TEST-done-2' },
  ],
});

afterEach(cleanup);

it('keeps manual actions separate from the executable count and renders them as text', () => {
  const action = 'Require individual jobs in the ruleset and check a fresh PR <b>TEST</b>';
  const { container } = render(<PlanView plan={{ ...plan('TEST-step-1'), operatorActions: [action] }} />);
  expect(screen.getByText(/2 steps/)).toBeInTheDocument();
  expect(within(screen.getByRole('list', { name: 'Plan steps' })).getAllByRole('listitem')).toHaveLength(2);
  expect(screen.getByRole('list', { name: 'Operator actions' })).toHaveTextContent(action);
  expect(container.querySelector('b')).toBeNull();
});

it('lists numbered titles and done-when lines', () => {
  render(<PlanView plan={plan('TEST-step-1')} />);
  const list = screen.getByRole('list', { name: 'Plan steps' });
  expect(list.tagName).toBe('OL');
  const steps = within(list).getAllByRole('listitem');
  expect(steps).toHaveLength(2);
  expect(steps[0]).toHaveTextContent('TEST-step-1');
  expect(steps[0]).toHaveTextContent('Done when: TEST-done-1');
  expect(steps[1]).toHaveTextContent('Done when: TEST-done-2');
  expect(screen.getByText(DIGEST.slice(0, 12), { exact: false })).toBeInTheDocument();
});

// The answer opens it, so the decision says it; a registered plan binds its own and is shown without.
it('says what approving it lets the agent open, when asked to', () => {
  const { rerender } = render(<PlanView plan={plan('TEST-step-1')} internet="every site" />);
  expect(screen.getByText(/the agent may open/)).toHaveTextContent('If you approve, the agent may open: every site. The check commands may open the same sites, and never the model.');
  rerender(<PlanView plan={plan('TEST-step-1')} />);
  expect(screen.queryByText(/the agent may open/)).toBeNull();
});

// A step title is model output from a ticket anyone could write: it is shown as text, never as markup.
it('renders titles as text', () => {
  const { container } = render(<PlanView plan={plan('<b>TEST-bold</b>')} />);
  expect(screen.getAllByRole('listitem')[0]).toHaveTextContent('<b>TEST-bold</b>');
  expect(container.querySelector('b')).toBeNull();
});

// artyomsv/code-spire#615: the plan decision is the last moment to say it before a run is spent.
it('says what happens to a build when the setup has no check commands', () => {
  const { rerender } = render(<PlanView plan={plan('TEST-step-1')} noChecks="TEST-outcome" />);
  expect(screen.getByText(/No check commands are set for this repository/)).toHaveTextContent('TEST-outcome');
  rerender(<PlanView plan={plan('TEST-step-1')} />);
  expect(screen.queryByText(/No check commands are set/)).toBeNull();
});

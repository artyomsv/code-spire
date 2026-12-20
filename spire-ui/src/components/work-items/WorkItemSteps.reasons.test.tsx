import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it } from 'vitest';
import WorkItemSteps from './WorkItemSteps';
import { decisionConflicts } from '../../test/decisionConflicts';
import { queryWrapper } from '../../test/queryWrapper';

// Why a decision closed, as the item's history keeps it: the words, never the code, and no advice to re-admit.
afterEach(cleanup);
const ASSISTED = { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' };
type Item = Parameters<typeof WorkItemSteps>[0]['item'];
function show(reason: string) {
  const value: Item = { id: 'TEST-item', generation: 1, phase: 'plan', reason, gate: null, effectiveModes: ASSISTED,
    workflowStatus: reason.startsWith('artifacts_') ? 'awaiting_input' : 'stopped',
    profile: { id: 'TEST-profile', name: 'TEST-assisted', version: 1 }, appliedLabels: [], ignoredLabels: [], people: [], builds: [], events: [] };
  return render(<MemoryRouter><WorkItemSteps item={value} current={null} /></MemoryRouter>, { wrapper: queryWrapper() });
}

it.each(decisionConflicts)('explains persisted %s at the current step', (reason, words) => {
  show(reason);
  const plan = screen.getByRole('listitem', { name: 'Step 3: Plan' });
  expect(plan).toHaveTextContent(words);
  expect(plan).not.toHaveTextContent(reason);
  if (!reason.startsWith('policy_')) expect(plan).not.toHaveTextContent(/policy changed/i);
  expect(plan).not.toHaveTextContent(/Re-admit/i);
});

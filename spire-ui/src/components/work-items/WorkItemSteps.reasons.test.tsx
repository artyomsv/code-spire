import { render, screen } from '@testing-library/react';
import { expect, it } from 'vitest';
import type { WorkItemDetail } from '../../api';
import ItemStatusBox from './ItemStatusBox';
import { decisionConflicts } from '../../test/decisionConflicts';
import { queryWrapper } from '../../test/queryWrapper';
import { detail } from './workItemTestFixture';

// Why a decision closed, as the item's history keeps it: the words, never the code, and no advice to re-admit.
function show(reason: string) {
  const value: WorkItemDetail = { ...detail(), phase: 'plan', reason, workflowStatus: reason.startsWith('artifacts_') ? 'awaiting_input' : 'stopped' };
  render(<ItemStatusBox item={value} actions={null} />, { wrapper: queryWrapper() });
}

it.each(decisionConflicts)('explains persisted %s where the item stands', (reason, words) => {
  show(reason);
  const box = screen.getByRole('region', { name: 'Where it stands' });
  expect(box).toHaveTextContent(words);
  expect(box).not.toHaveTextContent(reason);
  if (!reason.startsWith('policy_')) expect(box).not.toHaveTextContent(/policy changed/i);
  expect(box).not.toHaveTextContent(/Re-admit/i);
});

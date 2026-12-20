import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionPanel from './DecisionPanel';
import { decisionConflicts } from '../../test/decisionConflicts';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';

// A refused answer: what the panel says, and what it offers next.
const decided = vi.fn();

afterEach(cleanup);
beforeEach(() => {
  decided.mockReset();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
async function approvable() {
  const button = await screen.findByRole('button', { name: 'Approve' });
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}
function show() {
  return render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={decided} /></MemoryRouter>,
    { wrapper: queryWrapper() });
}

// The list of all open decisions stops at 100, so the panel asks for its own item's.
it('reads the open decision of its own item', async () => {
  show();
  await approvable();
  expect(api.approvals).toHaveBeenCalledWith(false, 'TEST-item');
});

it.each(decisionConflicts)('shows %s without promising a replacement when no gate is open', async (reason, words) => {
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => {
    vi.mocked(api.approvals).mockResolvedValue([]);
    vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate: null, reason,
      workflowStatus: reason.startsWith('artifacts_') ? 'awaiting_input' : 'stopped' });
    return Response.json({ reason }, { status: 409 });
  });
  show();
  fireEvent.click(await approvable());
  expect(await screen.findByRole('link', { name: /View the item/ })).toHaveAttribute('href', '/work-items/TEST-item');
  expect(screen.getByRole('alert')).toHaveTextContent(words);
  expect(screen.queryByRole('button', { name: /Review the new|Approve/ })).toBeNull();
  expect(screen.queryByText(/re-admit/i)).toBeNull();
  expect(decided).not.toHaveBeenCalled();
});

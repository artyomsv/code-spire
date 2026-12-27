import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionPanel from './DecisionPanel';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([{ ...row, gate: { ...row.gate, phase: 'land', artifact: 'b'.repeat(40) } }]);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});

/** The land preview of an open land decision that came with `threads`. */
async function previewWith(threads: gateway.LandThread[] | null | undefined) {
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue({ ...item, phase: 'land',
    land: { state: 'not_started', reason: null, message: null, method: 'squash', ticketRule: 'comment', branchDeleted: null, note: null, checks: null,
      attempt: 0, attemptsAllowed: 3, fixInProgress: false, handedOver: false, stoppable: true, threads } });
  render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
  return screen.findByRole('region', { name: 'What land will do' });
}

// artyomsv/code-spire#655: the approval covers the threads it lists, so the panel shows them first.
it('lists the review threads approving resolves', async () => {
  const preview = await previewWith([{ ref: 'TEST-1', loc: 'docs/TEST.md:3', severity: 'MAJOR', document: true },
    { ref: 'TEST-2', loc: 'TEST-file:7', severity: 'MINOR', document: false }]);
  expect(preview).toHaveTextContent('replies on these 2 review threads and resolves them before the merge');
  expect(preview).toHaveTextContent('one that is already resolved on GitHub stays as it is');
  expect(preview).toHaveTextContent('docs/TEST.md:3 · major, in a document');
  expect(preview).toHaveTextContent('TEST-file:7 · minor');
});
it('never lets a missing list read as "none are open"', async () => {
  expect(await previewWith(null)).toHaveTextContent('were not recorded for this decision, so approving resolves none');
});
it('says that an empty list resolves nothing', async () => {
  expect(await previewWith([])).toHaveTextContent('No open review thread will be resolved.');
});

// artyomsv/code-spire#774: after a takeover the server refuses /approve alone, so no merge promises it.
it('asks for the complete command to approve a merge', async () => {
  await previewWith([]);
  const other = screen.getByRole('region', { name: 'Other ways to answer' });
  expect(other).toHaveTextContent('/reject alone also works');
  expect(other).toHaveTextContent('To approve, post the complete command.');
  expect(other).not.toHaveTextContent('/approve or /reject alone');
});
it('still offers the short form for another decision', async () => {
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByRole('region', { name: 'Other ways to answer' })).toHaveTextContent('/approve or /reject alone also works');
});

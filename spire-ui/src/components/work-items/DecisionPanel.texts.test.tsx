import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import * as draft from './workDraftApi';
import DecisionPanel from './DecisionPanel';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';
import { LOSSY_TEXTS } from '../../test/lossyTexts';

// The texts in a decision: a person must see every word that they approve, and where each link goes.
afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
});
function show() { return render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() }); }

const writtenSha = 'b'.repeat(64);
function specGate(text: string) {
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate: { ...row.gate, phase: 'spec', artifact: writtenSha } }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, phase: 'spec', reason: 'specification_written', preparation: null });
  vi.spyOn(draft, 'workDraft').mockResolvedValue({ specification: { text, sha256: writtenSha, comment: null },
    plan: null, revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/issues/42' });
}

it('a spec gate folds nothing and keeps the order of the text', async () => {
  specGate('## Context\nTEST-context\n## Outcome\nTEST-outcome\n## Acceptance criteria\n- TEST-criterion [TEST](https://example.test/a)');
  show();
  fireEvent.click(await screen.findByRole('button', { name: 'Show formatted' }));
  const text = screen.getByLabelText('Specification text');
  expect(text.querySelector('details')).toBeNull();
  expect([...text.querySelectorAll('h2')].map(heading => heading.textContent)).toEqual(['Context', 'Outcome', 'Acceptance criteria']);
  expect(text).toHaveTextContent('(https://example.test/a)');
});

it('a prepared ticket shows where its links go and its exact source', async () => {
  const text = 'TEST [https://good.test](https://evil.test)  \nend';
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue({ ...evidence, specification: text });
  show();
  expect((await screen.findByLabelText('Specification text')).textContent).toBe(text);
  fireEvent.click(screen.getByRole('button', { name: 'Show formatted' }));
  expect(screen.getByLabelText('Specification text')).toHaveTextContent('(https://evil.test)');
});

it.each(LOSSY_TEXTS)('a prepared ticket opens on each character: %s', async text => {
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue({ ...evidence, specification: text });
  show();
  expect((await screen.findByLabelText('Specification text')).textContent).toBe(text);
});

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item } from '../../test/decisionPanelFixture';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { SIGNED_IN } from '../../test/workItemsList';
import { reviewPreview } from '../../test/resumeTestData';
import * as recovery from './resumeApi';
import WorkItemDetail from './WorkItemDetail';

const suspended = { ...item, gate: null, workflowStatus: 'suspended', reason: 'human_takeover' };
const control = { operator: '900123', observedHead: 'b'.repeat(40),
  note: 'Human activity observed; publication already in progress may complete' };

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: '', trackerStatus: 'open' });
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});
afterEach(cleanup);

function show() {
  return render(<MemoryRouter initialEntries={['/work-items/' + item.id]}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

it.each(['submitted a review', 'left an inline comment', 'commented on the pull request',
  'pushed to the branch', 'updated the pull request branch', 'edited the pull request'])(
  'shows who %s beside resume, including after reload', async action => {
    vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...suspended, control: { ...control, takeover: { login: 'TEST-person', action } } });
    for (let visit = 0; visit < 2; visit++) {
      const page = show();
      const resume = await screen.findByRole('button', { name: 'Recheck and resume' });
      expect(resume).toBeEnabled();
      const cause = screen.getByText('TEST-person').closest('p');
      expect(cause).toBeVisible();
      expect(cause).toHaveTextContent('TEST-person ' + action);
      expect(cause).toHaveTextContent(control.note);
      expect(resume.closest('.factory-body, .work-finished')).toContainElement(cause);
      expect(screen.getByText('Full history').closest('details')).not.toHaveAttribute('open');
      page.unmount();
    }
  });

it.each(['900123', null])('shows a legacy note with actor %s outside history', async operator => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...suspended, control: { ...control, operator } });
  show();
  const actor = await screen.findByText(operator ?? 'Unknown actor');
  expect(actor).toBeVisible();
  expect(actor.closest('p')).toHaveTextContent(control.note);
});

it('drops the cause on live resume and retains the operator note in history', async () => {
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...suspended,
    control: { ...control, takeover: { login: null, action: 'submitted a review' } } });
  show();
  expect((await screen.findByText('900123')).closest('p')).toHaveTextContent('900123 submitted a review');
  FakeSocket.open();
  await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
  vi.spyOn(recovery, 'resumePreview').mockResolvedValue(reviewPreview(suspended.revision));
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
  read.mockResolvedValue({ ...item, control: { ...control, operator: 'TEST-admin', note: 'TEST-reviewed head' } });
  FakeSocket.push({ changed: [item.id] });
  expect(await screen.findByText(/TEST-reviewed head/)).toHaveTextContent('TEST-admin');
  expect(screen.queryByText(/submitted a review/)).toBeNull();
  expect(screen.queryByRole('dialog')).toBeNull();
});

it.each([['active', 'human_takeover'], ['suspended', 'TEST-other']])(
  'hides stale attribution for %s with reason %s', async (workflowStatus, reason) => {
    vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...suspended, workflowStatus, reason,
      control: { ...control, takeover: { login: 'TEST-stale', action: 'submitted a review' } } });
    show();
    expect(await screen.findByText(/Operator: 900123/)).toHaveTextContent(control.note);
    expect(screen.queryByText(/TEST-stale|submitted a review/)).toBeNull();
  });

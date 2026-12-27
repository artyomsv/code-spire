import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { showDetail, deferred, SIGNED_IN, waitingItem } from './workItemTestFixture';

it('locks the plan decision while Stop is pending even when a live read changes the revision', async () => {
  const request = deferred<api.WorkItemOutcome>();
  vi.spyOn(api, 'stopLand').mockReturnValue(request.promise);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const current = vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  showDetail();
  fireEvent.change(await screen.findByRole('textbox', { name: 'Stop note' }), { target: { value: 'TEST-manual delivery' } });
  const decision = { name: 'Review the plan decision' };
  expect(screen.getByRole('button', decision)).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: 'Stop work item' }));
  fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
  await waitFor(() => expect(screen.getByRole('button', decision)).toBeDisabled());
  current.mockResolvedValue({ ...waitingItem(), revision: 2 });
  fireEvent.click(screen.getByRole('button', { name: 'Refresh workflow' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(screen.getByRole('button', decision)).toBeDisabled();
  expect(await screen.findByRole('textbox', { name: 'Stop note' })).toBeDisabled();
  current.mockResolvedValue({ ...waitingItem(), revision: 3, workflowStatus: 'stopped', gate: null });
  await act(async () => request.resolve({ reason: 'work_item_stopped_by_operator' }));
  await waitFor(() => expect(screen.queryByRole('button', decision)).toBeNull());
  expect(screen.queryByRole('button', { name: 'Stop work item' })).toBeNull();
  expect(api.stopLand).toHaveBeenCalledTimes(1);
});

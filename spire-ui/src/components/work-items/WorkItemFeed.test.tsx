import { act, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { item, detail, showDetail, deferred, SIGNED_IN, waitingItem } from './workItemTestFixture';

it('coalesces notices during the first read without exposing the obsolete decision', async () => {
  const first = deferred<Detail>(), follow = deferred<Detail>();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const reads = vi.spyOn(api, 'getWorkItem').mockReturnValueOnce(first.promise).mockReturnValueOnce(follow.promise);
  showDetail();
  await waitFor(() => expect(reads).toHaveBeenCalledTimes(1));
  for (let i = 0; i < 10; i++) FakeSocket.push({ changed: [item().id] });
  expect(reads).toHaveBeenCalledTimes(1);
  await act(async () => first.resolve(waitingItem()));
  expect(reads).toHaveBeenCalledTimes(2);
  expect(screen.queryByRole('button', { name: /Review the plan decision|Stop work item/ })).toBeNull();
  await act(async () => follow.resolve({ ...detail(), workflowStatus: 'stopped', reason: 'gate_rejected' }));
  expect(await screen.findByText('The work stopped')).toBeInTheDocument();
  expect(reads).toHaveBeenCalledTimes(2);
});

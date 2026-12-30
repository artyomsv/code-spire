import { screen, waitFor } from '@testing-library/react';
import { expect, it } from 'vitest';
import { FakeSocket, ORCHESTRATOR, renderWithFeeds, setupFeeds, warning } from '../test/attentionFeeds';

setupFeeds();

it('drops open and expired workflow alerts on the next attention frame after closure', async () => {
  await renderWithFeeds([
    { ...warning, code: 'WORK_APPROVAL_OPEN', subject: 'TEST-41', action: '/approvals' },
    { ...warning, code: 'WORK_APPROVAL_EXPIRED', subject: 'TEST-42', action: '/work-items/TEST-item' },
  ], []);
  await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
  FakeSocket.push(ORCHESTRATOR, []);
  await waitFor(() => expect(screen.queryByTestId('attention-count')).toBeNull());
});

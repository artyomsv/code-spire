import { afterEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import type { WorkItemSummary } from './workItemTypes';
import { resumeWorkItem } from './resumeApi';

afterEach(() => { vi.restoreAllMocks(); });

it('keeps other readmission errors available to the shared API handler', async () => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response('TEST-policy changed', { status: 409 }));
  await expect(resumeWorkItem({ id: 'TEST-item', revision: 12 } as WorkItemSummary, true, undefined, true))
    .rejects.toThrow('TEST-policy changed');
});

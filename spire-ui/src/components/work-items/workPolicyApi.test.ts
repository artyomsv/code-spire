import { beforeEach, expect, it, vi } from 'vitest';
import { apiFetch } from '../../auth';
import * as api from './workPolicyApi';
vi.mock('../../auth', () => ({ apiFetch: vi.fn() }));
const profile = { id: 'TEST-profile', name: 'TEST-name', version: 4 } as api.Profile;
beforeEach(() => { vi.mocked(apiFetch).mockReset().mockResolvedValue(new Response('{}', { status: 200 })); });
it('creates a version together with the repositories that move to it', async () => {
  await api.createVersion(profile, [{ repositoryId: 'TEST-repository', revision: 7 }]);
  expect(apiFetch).toHaveBeenCalledWith('/api/work-policy/profiles/versions', expect.objectContaining({ method: 'POST',
    body: JSON.stringify({ profile, repositories: [{ repositoryId: 'TEST-repository', revision: 7 }] }) }));
});
it('moves repositories to a version of the named profile', async () => {
  await api.moveToVersion('TEST-profile', 4, [{ repositoryId: 'TEST-repository', revision: 7 }]);
  expect(apiFetch).toHaveBeenCalledWith('/api/work-policy/profiles/TEST-profile/moves', expect.objectContaining({ method: 'POST',
    body: JSON.stringify({ version: 4, repositories: [{ repositoryId: 'TEST-repository', revision: 7 }] }) }));
});
it('surfaces the words of a refusal', async () => {
  vi.mocked(apiFetch).mockResolvedValue(new Response('Policy changed; reload it', { status: 400 }));
  await expect(api.createVersion(profile, [])).rejects.toThrow('Policy changed; reload it');
});

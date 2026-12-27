import { screen } from '@testing-library/react';
import { vi } from 'vitest';
import * as api from './workPolicyApi';
import * as repositories from '../repositories/repositoriesApi';

/** Test setup only: the Profiles page over stubbed APIs, shared by the test files about moving repositories. */
export const repository = (id: string): repositories.Repository => ({ id, scmType: 'github', forgeOrigin: 'https://github.example.test', workspace: 'TEST-owner', slug: id,
  enabled: true, revision: 1, reviewer: null, factory: null, reviewerMayApprove: true, blockApprovalAt: 'BLOCKER', verdictLabels: false,
  reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null });
export const version = (number: number): api.Profile => ({ id: 'TEST-profile', name: 'TEST-assisted', version: number, precedence: 10,
  modes: { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' },
  limits: { gateTtlSeconds: 3600, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] } });
/** Repository one uses v2 as its ceiling and v3 under a label; repository two uses v3. */
export const stored: Record<string, api.Policy> = {
  'TEST-one': { revision: 7, ceiling: version(2), mappings: { 'TEST-work': version(3) } },
  'TEST-two': { revision: 4, ceiling: version(3), mappings: {} },
};
/** What the server holds: a move changes it, so a policy read afterwards gives the moved one. */
export const server: Record<string, api.Policy> = {};
const moveOnServer = (profile: api.Profile, targets: api.MoveTarget[]): api.VersionResult => ({ profile,
  moved: targets.map(({ repositoryId, revision }) => {
    server[repositoryId] = { revision: revision + 1, ceiling: profile, mappings: {} };
    return { repositoryId, policy: server[repositoryId] };
  }) });
export const six = ['TEST-1', 'TEST-2', 'TEST-3', 'TEST-4', 'TEST-5', 'TEST-6'];
export const list = () => screen.queryByRole('list', { name: 'Repositories that will change' });

/** Two repositories on older versions, and a server that keeps what is moved. Call it before each test. */
export function stubProfileApis() {
  for (const id of Object.keys(server)) delete server[id];
  Object.assign(server, stored);
  vi.spyOn(repositories, 'fetchRepositories').mockResolvedValue([repository('TEST-one'), repository('TEST-two')]);
  vi.spyOn(api, 'profiles').mockResolvedValue([version(2), version(3)]);
  vi.spyOn(api, 'policy').mockImplementation(async id => server[id]);
  vi.spyOn(api, 'saveProfile').mockImplementation(async profile => profile);
  vi.spyOn(api, 'createVersion').mockImplementation(async (profile, targets) => moveOnServer(profile, targets));
  vi.spyOn(api, 'moveToVersion').mockImplementation(async (_id, number, targets) => moveOnServer(version(number), targets));
}

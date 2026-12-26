import { describe, expect, it } from 'vitest';
import type { Repository } from '../repositories/repositoriesApi';
import type { Policy, Profile } from './workPolicyApi';
import { policyInput, rowsOf } from './policyInput';
import { behind, groupProfiles, pickable, repositoryNames, usersOf } from './profileVersions';

const profile = (id: string, version: number, precedence = 10): Profile => ({ id, name: `${id}-name`, version, precedence,
  modes: { INTAKE: 'auto', SPEC: 'off', PLAN: 'off', BUILD: 'off', VERIFY: 'off', DELIVER: 'off', REVIEW: 'off', LAND: 'off' },
  limits: { gateTtlSeconds: 60, maxRunsPerItem: 1, maxStepsPerPlan: 1, maxWallClockSeconds: 60, maxCostMillicents: 1, maxCallsPerItem: 1, protectedPaths: [] } });
const repository = (id: string): Repository => ({ id, scmType: 'github', forgeOrigin: 'https://github.example.test', workspace: 'TEST-owner', slug: id,
  enabled: true, revision: 1, reviewer: null, factory: null, reviewerMayApprove: true, blockApprovalAt: 'BLOCKER', verdictLabels: false,
  reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null });
const policy = (revision: number, ceiling: Profile | null, mappings: Record<string, Profile> = {}): Policy => ({ revision, ceiling, mappings });

describe('groupProfiles', () => {
  it('gives each profile once, by precedence, with its older versions newest first', () => {
    const groups = groupProfiles([profile('TEST-late', 1, 20), profile('TEST-a', 1), profile('TEST-a', 10), profile('TEST-a', 9)]);
    expect(groups.map(group => [group.current.id, group.current.version, group.older.map(older => older.version)]))
      .toEqual([['TEST-a', 10, [9, 1]], ['TEST-late', 1, []]]);
  });
  it('is empty without profiles', () => expect(groupProfiles([])).toEqual([]));
});

describe('repositoryNames', () => {
  it('adds the forge only to repositories that share a path', () => {
    const one = repository('TEST-one'), twin = { ...one, id: 'TEST-twin', forgeOrigin: 'https://second.example.test' };
    expect(repositoryNames([one, twin, repository('TEST-two')])).toEqual({
      'TEST-one': 'TEST-owner/TEST-one · https://github.example.test', 'TEST-twin': 'TEST-owner/TEST-one · https://second.example.test',
      'TEST-two': 'TEST-owner/TEST-two' });
  });
  it('adds the kind of forge when two share the address too', () => {
    const one = repository('TEST-one'), kind = { ...one, id: 'TEST-kind', scmType: 'gitlab' };
    const elsewhere = { ...one, id: 'TEST-elsewhere', forgeOrigin: 'https://second.example.test' };
    expect(repositoryNames([one, kind, elsewhere])).toEqual({
      'TEST-one': 'TEST-owner/TEST-one · https://github.example.test · github', 'TEST-kind': 'TEST-owner/TEST-one · https://github.example.test · gitlab',
      'TEST-elsewhere': 'TEST-owner/TEST-one · https://second.example.test' });
  });
  it('names a user of a profile with its forge when only the other registration uses another profile', () => {
    const one = repository('TEST-one'), twin = { ...one, id: 'TEST-twin', forgeOrigin: 'https://second.example.test' };
    expect(usersOf('TEST-a', [one, twin], { 'TEST-one': policy(1, profile('TEST-a', 1)) }).map(user => user.repository))
      .toEqual(['TEST-owner/TEST-one · https://github.example.test']);
  });
});

describe('usersOf', () => {
  it('collects every version one repository uses, lowest first, with its labels by name', () => {
    const users = usersOf('TEST-a', [repository('TEST-one')], { 'TEST-one': policy(7, profile('TEST-a', 3),
      { 'TEST-z': profile('TEST-a', 2), 'TEST-b': profile('TEST-a', 2), 'TEST-c': profile('TEST-other', 2) }) });
    expect(users).toEqual([{ repositoryId: 'TEST-one', repository: 'TEST-owner/TEST-one', revision: 7,
      uses: [{ version: 2, ceiling: false, labels: ['TEST-b', 'TEST-z'] }, { version: 3, ceiling: true, labels: [] }] }]);
  });
  it('leaves out a repository that uses another profile, and one whose policy was not read', () => {
    expect(usersOf('TEST-a', [repository('TEST-one'), repository('TEST-two')], { 'TEST-one': policy(1, profile('TEST-other', 1)) })).toEqual([]);
  });
});

describe('behind', () => {
  it('keeps a repository when any of its uses is below the version', () => {
    const repositories = [repository('TEST-mixed'), repository('TEST-new')];
    const users = usersOf('TEST-a', repositories, {
      'TEST-mixed': policy(1, profile('TEST-a', 2), { 'TEST-x': profile('TEST-a', 3) }), 'TEST-new': policy(1, profile('TEST-a', 3)) });
    expect(behind(users, 3).map(user => user.repositoryId)).toEqual(['TEST-mixed']);
    expect(behind(users, 4).map(user => user.repositoryId)).toEqual(['TEST-mixed', 'TEST-new']);
    expect(behind(users, 2)).toEqual([]);
  });
});

describe('pickable', () => {
  const profiles = [profile('TEST-a', 1), profile('TEST-a', 2), profile('TEST-a', 3), profile('TEST-b', 1, 20)];
  const newest = [{ value: 'TEST-a:3', label: 'TEST-a-name v3' }, { value: 'TEST-b:1', label: 'TEST-b-name v1' }];
  it('offers each profile once, at its newest version', () => {
    expect(pickable(profiles)).toEqual(newest);
    expect(pickable(profiles, undefined)).toEqual(newest);
    expect(pickable(profiles, 'TEST-a:3')).toEqual(newest);
  });
  it('keeps a saved older version beside its own profile', () => {
    expect(pickable(profiles, 'TEST-a:2')).toEqual([newest[0], { value: 'TEST-a:2', label: 'TEST-a-name v2 (older)' }, newest[1]]);
  });
});

describe('policyInput', () => {
  it('still accepts a saved older version', () => {
    const saved = policy(7, profile('TEST-a', 1), { 'TEST-x': profile('TEST-a', 2) });
    expect(policyInput(7, 'TEST-a:1', rowsOf(saved), [profile('TEST-a', 1), profile('TEST-a', 2), profile('TEST-a', 3)]))
      .toEqual({ revision: 7, ceiling: { id: 'TEST-a', version: 1 }, mappings: { 'TEST-x': { id: 'TEST-a', version: 2 } } });
  });
});

import { cleanup, render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { queryWrapper } from '../../test/queryWrapper';
import { BARE_ITEM, AllSteps, step, type StepItem } from '../../test/workItemSteps';
import * as preparationApi from './workPreparationApi';

afterEach(cleanup);

const artifact: preparationApi.Artifact = { sha256: 'c'.repeat(64), origin: 'STORED',
  location: { ref: { type: 'GITHUB', origin: 'https://forge.example.test', projectId: 'TEST', issueId: '81' }, issueKey: '81', link: 'https://forge.example.test/81' } };
const prepared = (bindingVersion: number): StepItem => ({ ...BARE_ITEM, id: 'TEST-item', generation: 1, phase: 'build', workflowStatus: 'active', reason: 'phase_started',
  effectiveModes: {}, profile: null, appliedLabels: [], ignoredLabels: [], people: [], builds: [], gate: null, events: [],
  preparation: { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'd'.repeat(40), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'system:draft@1', bindingVersion } });

// The page said "one step" of a plan with six: only a plan made from its ticket has one by its form.
it('calls a plan one step only when it was not written step by step', () => {
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
  const { rerender } = render(<MemoryRouter><AllSteps item={prepared(5)} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(step('Plan').getByText(/Plan composed from/)).toHaveTextContent('one step');
  rerender(<MemoryRouter><AllSteps item={prepared(6)} /></MemoryRouter>);
  expect(step('Plan').getByText(/Plan composed from/)).not.toHaveTextContent('one step');
});

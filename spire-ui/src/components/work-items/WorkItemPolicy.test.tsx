import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import WorkItemPolicy from './WorkItemPolicy';

afterEach(cleanup);
it('shows requested and effective profiles with the clamp reason', () => {
  render(<WorkItemPolicy item={{ profile: { id: 'TEST-high', name: 'TEST-autonomous', version: 2 },
    ceiling: { id: 'TEST-low', name: 'TEST-assisted', version: 3 }, policyReason: 'policy_clamped',
    effectiveModes: { PLAN: 'approve', DELIVER: 'draft_pr' }, admittedModes: { PLAN: 'auto', DELIVER: 'pr' } }} />);
  const policy = within(screen.getByRole('region', { name: 'Work item policy' }));
  expect(policy.getByText('Selected profile: TEST-autonomous v2')).toBeInTheDocument();
  expect(policy.getByText('Repository ceiling: TEST-assisted v3')).toBeInTheDocument();
  expect(policy.getByText('The effective policy is restricted by another label, the admission version, or the ceiling.')).toBeInTheDocument();
  expect(policy.getByRole('row', { name: 'plan approve auto' })).toBeInTheDocument();
  expect(policy.getByRole('row', { name: 'deliver draft_pr pr' })).toBeInTheDocument();
});

const limited: Parameters<typeof WorkItemPolicy>[0]['item'] = { profile: null, ceiling: null, policyReason: 'policy_selected', effectiveModes: {}, admittedModes: {},
  effectiveLimits: { gateTtlSeconds: 3600, maxRunsPerItem: 9, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 1, maxCallsPerItem: 40, protectedPaths: [] } };
it('shows the builds of the plan and the repairs as two limits', () => {
  render(<WorkItemPolicy item={{ ...limited, progress: { runs: 9, repairs: 6 }, maxRepairs: 15 }} />);
  expect(screen.getByText('Builds of the plan').nextElementSibling).toHaveTextContent(/^9$/);
  expect(screen.getByText('Repairs per item').nextElementSibling).toHaveTextContent(/^6 of 15 used$/);
});
it('shows no repairs when the server could not count them', () => {
  render(<WorkItemPolicy item={{ ...limited, maxRepairs: null }} />);
  expect(screen.getByText('Builds of the plan')).toBeInTheDocument();
  expect(screen.queryByText('Repairs per item')).toBeNull();
});

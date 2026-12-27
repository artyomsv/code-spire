import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { LandView } from '../../api';
import WorkItemSteps from './WorkItemSteps';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';

afterEach(cleanup);
beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

type Item = Parameters<typeof WorkItemSteps>[0]['item'];
const MODES = { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' };
const step = (name: string) => within(screen.getByRole('listitem', { name: (accessible) => /^Step \d: (.*)$/.exec(accessible)?.[1] === name }));

// artyomsv/code-spire#655: a blocked land named no cause.
function blocksOf(blocks: LandView['blocks']) {
  const item: Item = { id: 'TEST-item', generation: 1, phase: 'land', workflowStatus: 'awaiting_input', reason: 'land_blocked', effectiveModes: MODES,
    profile: { id: 'TEST-profile', name: 'TEST-assisted', version: 1 }, appliedLabels: [], ignoredLabels: [], people: [], builds: [], gate: null, events: [],
    land: { state: 'handed', reason: 'land_blocked', message: null, checks: null, method: 'squash', ticketRule: 'comment', branchDeleted: null, note: null,
      attempt: 0, attemptsAllowed: 3, fixInProgress: false, handedOver: true, stoppable: true, blocks } };
  render(<MemoryRouter><WorkItemSteps item={item} current={<span>TEST-current action</span>} /></MemoryRouter>, { wrapper: queryWrapper() });
  return step('Land').getByRole('region', { name: 'What blocks the merge' });
}
it('names the open threads that block the merge, with links', () => {
  const blocks = blocksOf({ found: [{ rule: 'UNRESOLVED_THREADS', required: true, have: 2, need: null,
    items: [{ name: 'docs/TEST.md:3', url: 'https://forge.example.test/TEST#7001' }] }], unread: [] });
  expect(blocks).toHaveTextContent('2 review threads are not resolved, and the branch requires every thread resolved.');
  expect(within(blocks).getByRole('link', { name: 'docs/TEST.md:3' })).toHaveAttribute('href', 'https://forge.example.test/TEST#7001');
  expect(blocks).toHaveTextContent('1 more on the pull request');
  expect(blocks).not.toHaveTextContent('not known for certain');
});
it('names a missing approval and a check', () => {
  const blocks = blocksOf({ unread: [], found: [
    { rule: 'MISSING_APPROVAL', required: true, have: 1, need: 2, items: [] },
    { rule: 'REQUIRED_CHECK', required: true, have: null, need: null, items: [{ name: 'TEST-ci', url: null }] }] });
  expect(blocks).toHaveTextContent('An approving review is missing: 1 of 2.');
  expect(blocks).toHaveTextContent('A required check has not passed.');
  expect(blocks).toHaveTextContent('TEST-ci');
});
// Another owner of the same files can have approved, which GitHub's list of requests does not show.
it('names a code owner as a possible cause only', () => {
  const blocks = blocksOf({ unread: [], found: [{ rule: 'CODE_OWNER', required: false, have: null, need: null, items: [{ name: 'TEST-owners', url: null }] }] });
  expect(blocks).toHaveTextContent('A code owner may still have to approve.');
  expect(blocks).toHaveTextContent('TEST-owners');
  expect(blocks).toHaveTextContent('the cause is not known for certain');
});
it('says that the cause is not known, and what could not be read', () => {
  const blocks = blocksOf({ found: [], unread: ['BRANCH_RULES', 'UNRESOLVED_THREADS'] });
  expect(blocks).toHaveTextContent('the cause is not known for certain');
  expect(blocks).toHaveTextContent('Could not be read: the rules of the branch, the review threads.');
});

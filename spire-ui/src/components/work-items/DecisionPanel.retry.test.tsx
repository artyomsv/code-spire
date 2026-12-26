import { render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionPanel from './DecisionPanel';
import { evidence, failedItem, resultGateRow } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';
import { SIGNED_IN } from '../../test/workItemsList';

// artyomsv/code-spire#767: the plan and the repairs of its pull request have a count each, and Retry build names its own.
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'approvals').mockResolvedValue([resultGateRow]);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
function show(item: gateway.WorkItemDetail) {
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  return render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
}
const ifApproved = () => screen.findByRole('region', { name: 'If you approve' });

const inLandFix: gateway.WorkItemDetail = { ...failedItem, land: { state: 'fixing', reason: 'land_conflict', message: null, checks: null, method: 'squash', ticketRule: 'comment',
  branchDeleted: null, note: null, attempt: 1, attemptsAllowed: 3, fixInProgress: true, handedOver: false, stoppable: false } };
const afterReviewFix: gateway.WorkItemDetail = { ...failedItem, events: [{ sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested',
  occurredAt: '1970-01-01T00:00:00Z', generation: failedItem.generation }] };
const COUNTS_AS_BUILD = /It counts as a build of the plan\.$/, COUNTS_AS_REPAIR = /It counts as a repair of this item, not as a build of the plan\.$/;
const NO_BUILDS = 'No build starts: this item has no builds of the plan left. It stops at that limit, and an administrator can raise it.';
const NO_REPAIRS = 'No build starts: this item has no repairs left. It stops at that limit, and an administrator can raise it.';

it('says that a retry of a plan counts as a build of the plan', async () => {
  show(failedItem);
  expect(await screen.findByText(COUNTS_AS_BUILD)).toBeInTheDocument();
});
it('says that a retry inside a land fix counts as a repair', async () => {
  show(inLandFix);
  expect(await screen.findByText(COUNTS_AS_REPAIR)).toBeInTheDocument();
});
it.each([[true, COUNTS_AS_REPAIR], [false, COUNTS_AS_BUILD]])('asks the server whether a review fix is in progress: %s', async (inProgress, text) => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress, handedOver: false, stoppable: false, rounds: [] });
  show(afterReviewFix);
  expect(await screen.findByText(text)).toBeInTheDocument();
});
it.each<[string, () => Promise<never>]>([
  ['is being read', () => new Promise(() => {})],
  ['cannot be read', () => Promise.reject(new Error('TEST-unreadable'))],
])('promises no build and names no count while the review fix %s', async (_, answer) => {
  const read = vi.spyOn(preparation, 'workReviewFixes').mockImplementation(answer);
  show({ ...afterReviewFix, progress: { runs: 5, repairs: 15 }, maxRepairs: 15 });
  await waitFor(() => expect(read).toHaveBeenCalled());
  expect(await screen.findByText(/Retry build continues this item if its limits still allow a build/)).toBeInTheDocument();
  expect(screen.queryByText(/A new build starts/)).toBeNull();
  expect(screen.queryByText(/It counts as/)).toBeNull();
  expect(screen.queryByText(/No build starts/)).toBeNull();
});

it('says that no build starts when the repairs are used up', async () => {
  show({ ...inLandFix, progress: { runs: 1, repairs: 15 }, maxRepairs: 15 });
  expect(await ifApproved()).toHaveTextContent(NO_REPAIRS);
  expect(screen.queryByText(/A new build starts/)).toBeNull();
});
it('says the same inside a review fix once the server has answered', async () => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: true, handedOver: false, stoppable: false, rounds: [] });
  show({ ...afterReviewFix, progress: { runs: 1, repairs: 15 }, maxRepairs: 15 });
  expect(await screen.findByText(NO_REPAIRS)).toBeInTheDocument();
});
it('says that no build starts when the builds of the plan are used up', async () => {
  show({ ...failedItem, progress: { runs: 5, repairs: 0 }, maxRepairs: 15 });
  expect(await ifApproved()).toHaveTextContent(NO_BUILDS);
  expect(screen.queryByText(/A new build starts/)).toBeNull();
});
it.each([['a repair', inLandFix], ['a build of the plan', failedItem]])('says that a maximum of 0 builds stops %s', async (_, item) => {
  show({ ...item, effectiveLimits: { ...item.effectiveLimits!, maxRunsPerItem: 0 }, progress: { runs: 0, repairs: 0 }, maxRepairs: 15 });
  expect(await ifApproved()).toHaveTextContent('No build starts: the limit for builds of the plan is 0, which stops every build, repairs too.');
});
// Each retry looks at its own count, and the last free one still starts.
it.each<[string, gateway.WorkItemDetail, RegExp]>([
  ['a repair with one repair left and no builds left', { ...inLandFix, progress: { runs: 5, repairs: 14 }, maxRepairs: 15 }, COUNTS_AS_REPAIR],
  ['a build with one build left and no repairs left', { ...failedItem, progress: { runs: 4, repairs: 15 }, maxRepairs: 15 }, COUNTS_AS_BUILD],
  ['a repair whose limit the server cannot read', { ...inLandFix, progress: { runs: 1, repairs: 15 }, maxRepairs: null }, COUNTS_AS_REPAIR],
])('keeps the ordinary text for %s', async (_, item, text) => {
  show(item);
  const section = await ifApproved();
  expect(section).toHaveTextContent(text === COUNTS_AS_REPAIR ? "A new build starts from the pull request's last commit" : "A new build starts from this build's last commit");
  expect(section).toHaveTextContent(text);
  expect(section).not.toHaveTextContent('No build starts');
});

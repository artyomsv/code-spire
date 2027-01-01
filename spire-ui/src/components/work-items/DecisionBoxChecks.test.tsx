import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import * as approvalsApi from './approvalsApi';
import * as draftApi from './workDraftApi';
import * as preparationApi from './workPreparationApi';
import { BINDING, SIGNED_IN, deferred, openGate, prepared, showDetail, waitingItem } from './workItemTestFixture';

// The approved picture has the checks beside the answer that lets them run, and the plan below does not repeat them.
const DIGEST = 'd'.repeat(64);
const PREPARED_NOTE = 'Your approval covers the exact tools. A later app update does not change them for this ticket.';
const SETUP_NOTE = 'These are the checks of the build setup now.';
const WRITTEN_NOTE = 'Approval locks in the tools supplied by the app version running when your approval is registered. An app update while this page is open can change which versions you get.';
function expectNoToolsNote() {
  expect(screen.queryByText(/Your approval covers the exact tools/)).toBeNull();
  expect(screen.queryByText(/Approval locks in the tools/)).toBeNull();
}

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([openGate()]);
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-the one step', binding: BINDING });
});

const box = () => within(screen.getByRole('region', { name: 'Where it stands' }));
const plan = () => within(screen.getByRole('region', { name: 'Step 3: Plan' }));
const cells = (table: HTMLElement) => within(table).getAllByRole('row').slice(1).map(row => within(row).getAllByRole('cell').map(cell => cell.textContent));
const isBefore = (first: HTMLElement, second: HTMLElement) => !!(first.compareDocumentPosition(second) & Node.DOCUMENT_POSITION_FOLLOWING);
const note = () => box().getByLabelText('Decision note', { selector: 'textarea' });
/** The plan is on screen and its texts were read, so a table that is missing is missing for good. */
const approvable = () => waitFor(() => expect(box().getByRole('button', { name: 'Approve' })).toBeEnabled());

const bound = () => ({ ...prepared(), verifyCommands: ['TEST-a', 'TEST-b'], checkImages: [{ base: 'TEST-base', blocks: [{ id: 'test-jdk21' }] }, { base: null, blocks: [] }] });
function showPrepared(item: Partial<Detail> = {}, search = '') {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...waitingItem(), preparation: bound(), toolNames: { 'test-jdk21': 'TEST JDK 21' }, ...item });
  showDetail(search);
}
function showWritten(more: Partial<draftApi.WorkDraftView> = {}) {
  const gate = { ...openGate().gate, artifact: DIGEST };
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...waitingItem(), preparation: null, generated: true, gate, effectiveModes: { VERIFY: 'auto' } } as Detail);
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue({ specification: null, revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/42',
    plan: { text: '{}', sha256: DIGEST, comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST one', doneWhen: 'TEST-done' }] },
    checksDeclared: true, checks: [{ command: 'TEST-now', tools: ['test-node'] }], toolNames: { 'test-node': 'TEST Node' }, ...more });
  showDetail();
}

it('has the bound checks of a prepared task above the note, and not in the plan below', async () => {
  showPrepared();
  await waitFor(() => expect(cells(box().getByRole('table', { name: 'Checks' }))).toEqual([['TEST-a', 'TEST JDK 21'], ['TEST-b', 'agent image']]));
  await approvable();
  expect(box().getByText(PREPARED_NOTE)).toBeInTheDocument();
  expect(screen.queryByText(/Approval locks in the tools/)).toBeNull();
  expect(isBefore(box().getByRole('table', { name: 'Checks' }), note())).toBe(true);
  expect(plan().getByText('TEST-the one step')).toBeInTheDocument();
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
});

it('has the checks of the build setup for a written plan, once', async () => {
  showWritten();
  await approvable();
  expect(cells(box().getByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'TEST Node']]);
  expect(box().getByText(`${SETUP_NOTE} ${WRITTEN_NOTE}`)).toBeInTheDocument();
  expect(screen.queryByText(/Your approval covers the exact tools/)).toBeNull();
  expect(plan().getByRole('list', { name: 'Plan steps' })).toBeInTheDocument();
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
});

it('keeps the checks in the box while another step is open', async () => {
  showPrepared({}, '?step=build');
  expect(await screen.findByRole('button', { name: 'Show the plan' })).toBeInTheDocument();
  expect(box().getByRole('table', { name: 'Checks' })).toBeInTheDocument();
});

it('says in the box that the tools are refused, and promises nothing', async () => {
  showWritten({ toolNames: {}, toolsRefusal: 'verify_tools:1:tool_unknown:test-node' });
  await approvable();
  expect(box().getByRole('alert')).toHaveTextContent('Check 1 of the build setup uses the tool test-node, which this version does not have.');
  expect(screen.getAllByText(/which this version does not have/)).toHaveLength(1);
  expect(cells(box().getByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'test-node']]);
  expect(box().getByText(SETUP_NOTE)).toBeInTheDocument();
  expectNoToolsNote();
});

it('shows only the setup note for a written plan without tools', async () => {
  showWritten({ checks: [{ command: 'TEST-now', tools: [] }] });
  await approvable();
  expect(cells(box().getByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'agent image']]);
  expect(box().getByText(SETUP_NOTE)).toBeInTheDocument();
  expectNoToolsNote();
});

it('makes no promise for a prepared ticket without tools', async () => {
  showPrepared({ preparation: { ...bound(), checkImages: [] } });
  await approvable();
  expect(box().getByRole('table', { name: 'Checks' })).toBeInTheDocument();
  expectNoToolsNote();
});

// artyomsv/code-spire#615: the plan decision is the last moment to say it before a run is spent.
it('says in the box what happens when the build setup has no checks', async () => {
  showWritten({ checksDeclared: false, checks: [] });
  await approvable();
  expect(box().getByText(/No check commands are set for this repository/)).toHaveTextContent('Each build goes on without verification');
  expect(screen.getAllByText(/No check commands are set/)).toHaveLength(1);
  expect(screen.queryByRole('table', { name: 'Checks' })).toBeNull();
  expectNoToolsNote();
});

it('has no checks of a build setup that was saved since the plan was begun', async () => {
  showWritten({ setupChanged: true });
  await approvable();
  expect(plan().getByRole('alert')).toHaveTextContent('The build setup of this repository was saved after the factory began to write this plan.');
  expect(screen.queryByRole('table', { name: 'Checks' })).toBeNull();
  expectNoToolsNote();
});

// The box has no checks when nothing can be answered, so without this they were nowhere.
it('has the checks with the plan after the answer, until the item is read again', async () => {
  showPrepared();
  await approvable();
  vi.spyOn(approvalsApi, 'answer').mockResolvedValue();
  vi.mocked(api.getWorkItem).mockReturnValue(deferred<Detail>().promise);
  fireEvent.click(box().getByRole('button', { name: 'Approve' }));
  expect(await box().findByText(/Your decision is recorded/)).toBeInTheDocument();
  expect(plan().getByRole('table', { name: 'Checks' })).toBeInTheDocument();
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
});

it('has the checks with the plan while a replaced decision waits for its review', async () => {
  showPrepared();
  await approvable();
  const gate = { ...openGate().gate, id: 'TEST-next-gate' };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), preparation: bound(), revision: 2, gate });
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  FakeSocket.push({ changed: ['TEST-item-0'] });
  expect(await box().findByRole('button', { name: 'Review the new plan decision' })).toBeInTheDocument();
  await waitFor(() => expect(plan().getByRole('table', { name: 'Checks' })).toBeInTheDocument());
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
});

it('leaves the checks in the step of another decision', async () => {
  const gate = { ...openGate().gate, phase: 'build' };
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  showPrepared({ phase: 'build', gate });
  await approvable();
  expect(within(screen.getByRole('region', { name: 'Step 4: Build' })).getByRole('table', { name: 'Checks' })).toBeInTheDocument();
  expect(box().queryByRole('table', { name: 'Checks' })).toBeNull();
});

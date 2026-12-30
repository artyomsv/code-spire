import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { BARE_ITEM } from '../../test/workItemSteps';
import DraftArtifact from './DraftArtifact';
import PlanSteps from './PlanSteps';
import * as draftApi from './workDraftApi';
import type { PlanStep } from './workDraftApi';
import { useWorkItemChanges } from './useWorkItemChanges';
import * as preparationApi from './workPreparationApi';
import type { StepRow } from './workPreparationApi';

afterEach(cleanup);
beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

const steps: PlanStep[] = [1, 2, 3].map(number => ({ id: `TEST-s${number}`, title: `TEST-title-${number}`,
  instruction: `TEST-instruction-${number}`, doneWhen: `TEST-done-${number}` }));
const row = (index: number, state: StepRow['state'], overrides: Partial<StepRow> = {}): StepRow =>
  ({ index, title: steps[index].title, state, head: null, summaryState: null, summary: null, ...overrides });
function showPlan(read: typeof preparationApi.workSteps) {
  vi.spyOn(preparationApi, 'workSteps').mockImplementation(read);
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue({ specification: null, revisions: { specification: 0, plan: 0 }, ticketLink: 'https://example.test/',
    plan: { text: 'TEST', sha256: 'b'.repeat(64), comment: null, steps } });
  renderPlan();
}
function Feed() {
  useWorkItemChanges();
  return null;
}
function renderPlan() {
  const artifact = { sha256: 'c'.repeat(64), location: { ref: { type: 'GITHUB', origin: 'https://example.test', projectId: 'TEST', issueId: '1' }, issueKey: '1', link: 'https://example.test/1' } };
  render(<><Feed /><DraftArtifact part="plan" item={{ ...BARE_ITEM,
    events: [{ sequence: 1, type: 'DRAFT_ARTIFACT_WRITTEN', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation: 1 }],
    preparation: { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'd'.repeat(40), harness: 'TEST', model: 'TEST', registeredBy: 'TEST', bindingVersion: 6 } }} /></>,
  { wrapper: queryWrapper() });
}
const detail = () => within(screen.getByRole('region', { name: /^Plan step/ }));
const tab = (name: string) => detail().getByRole('tab', { name });

it('opens the step that runs, else the first', () => {
  const { rerender } = render(<PlanSteps steps={steps} rows={[]} />);
  expect(detail().getByRole('heading')).toHaveTextContent('TEST-title-1');
  rerender(<PlanSteps steps={steps} rows={[row(0, 'passed'), row(1, 'building')]} />);
  expect(detail().getByRole('heading')).toHaveTextContent('TEST-title-2');
});

it('keeps the step a person picked when another one starts', () => {
  const { rerender } = render(<PlanSteps steps={steps} rows={[row(0, 'building')]} />);
  fireEvent.click(screen.getByRole('button', { name: /TEST-title-3/ }));
  expect(detail().getByText('TEST-done-3')).toBeInTheDocument();
  rerender(<PlanSteps steps={steps} rows={[row(0, 'passed'), row(1, 'building')]} />);
  expect(detail().getByRole('heading')).toHaveTextContent('TEST-title-3');
});

it('shows one text at a time and moves between them with the arrow keys', () => {
  render(<PlanSteps steps={steps} rows={[]} />);
  expect(detail().getByText('TEST-done-1')).toBeInTheDocument();
  expect(detail().queryByText('TEST-instruction-1')).toBeNull();
  fireEvent.keyDown(tab('Done when'), { key: 'ArrowRight' });
  expect(tab('Instructions')).toHaveAttribute('aria-selected', 'true');
  expect(tab('Instructions')).toHaveFocus();
  expect(detail().getByText('TEST-instruction-1')).toBeInTheDocument();
  fireEvent.keyDown(tab('Instructions'), { key: 'ArrowRight' });
  fireEvent.keyDown(tab('Build result'), { key: 'ArrowRight' });
  expect(tab('Done when')).toHaveFocus();
});

it('shows a paragraph as points, and a text with its own list as it is', () => {
  render(<PlanSteps steps={[{ ...steps[0], doneWhen: 'TEST one. Then two.', instruction: 'TEST do. This:\n- TEST-a. B\n- TEST-c' }]} rows={[]} />);
  expect(detail().getAllByRole('listitem').map(item => item.textContent)).toEqual(['TEST one.', 'Then two.']);
  fireEvent.click(tab('Instructions'));
  expect(detail().getAllByRole('listitem').map(item => item.textContent)).toEqual(['TEST-a. B', 'TEST-c']);
});

it.each(['TEST **one. Two** three. Four.', 'TEST [the doc. Read it](https://example.test/). Then.', 'TEST do this: 1. Open it. 2. Edit it.'])('does not cut %j', text => {
  render(<PlanSteps steps={[{ ...steps[0], doneWhen: text }]} rows={[]} />);
  expect(detail().queryAllByRole('listitem')).toHaveLength(0);
});

it('keeps the step whose texts a person opened', () => {
  const { rerender } = render(<PlanSteps steps={steps} rows={[row(0, 'building')]} />);
  fireEvent.click(tab('Instructions'));
  rerender(<PlanSteps steps={steps} rows={[row(0, 'passed'), row(1, 'building')]} />);
  expect(detail().getByText('TEST-instruction-1')).toBeInTheDocument();
});

it('opens the step that failed', () => {
  render(<PlanSteps steps={steps} rows={[row(0, 'passed'), row(1, 'failed')]} />);
  expect(detail().getByRole('heading')).toHaveTextContent('TEST-title-2');
});

it('names the commit of a step that stopped while it was checked', () => {
  render(<PlanSteps steps={steps} rows={[row(0, 'waiting', { head: '2'.repeat(40) })]} />);
  fireEvent.click(tab('Build result'));
  expect(detail().getByText('2222222')).toBeInTheDocument();
  expect(detail().queryByText('Nothing was built for this step yet.')).toBeNull();
});

it('says that a stopped step left no summary', () => {
  render(<PlanSteps steps={steps} rows={[row(0, 'waiting', { summaryState: 'summary_missing' })]} />);
  fireEvent.click(tab('Build result'));
  expect(detail().getByText('No decisions recorded')).toBeInTheDocument();
});

it('keeps the step whose source a person opened', () => {
  const { rerender } = render(<PlanSteps steps={steps} rows={[row(0, 'building')]} />);
  fireEvent.click(detail().getByRole('button', { name: 'Show source' }));
  rerender(<PlanSteps steps={steps} rows={[row(0, 'passed'), row(1, 'building')]} />);
  expect(detail().getByText('TEST-done-1').tagName).toBe('PRE');
});

it('shows what was built, and what was not as planned first', () => {
  render(<PlanSteps steps={steps} rows={[row(0, 'passed', { head: '1'.repeat(40), summaryState: 'recorded',
    summary: { decisions: ['<b>TEST-decision</b>'], alternativesRejected: [], deviations: ['TEST-deviation'] } })]} />);
  fireEvent.click(tab('Build result'));
  expect(detail().getByText('Passed')).toBeInTheDocument();
  expect(detail().getByText('1111111')).toBeInTheDocument();
  expect(detail().getAllByRole('heading', { level: 5 }).map(heading => heading.textContent)).toEqual(['Not as planned 1', 'Decided 1']);
  expect(detail().getByText('<b>TEST-decision</b>')).toBeInTheDocument();
});

it('says plainly when nothing was built, and when the reader may not know', () => {
  const { rerender } = render(<PlanSteps steps={steps} rows={[row(0, 'waiting')]} />);
  fireEvent.click(tab('Build result'));
  expect(detail().getByText('Nothing was built for this step yet.')).toBeInTheDocument();
  rerender(<PlanSteps steps={steps} rows={[]} problem="TEST-problem" />);
  expect(screen.getByText('TEST-problem')).toBeInTheDocument();
});

it('ticks what must be true, in green only for a step that passed', () => {
  const { container } = render(<PlanSteps steps={steps} rows={[row(0, 'passed')]} />);
  expect(container.querySelector('.ticks')).toHaveClass('passed');
  fireEvent.click(screen.getByRole('button', { name: /TEST-title-2/ }));
  expect(container.querySelector('.ticks')).not.toHaveClass('passed');
});

it('does not say that a step builds while it waits for a slot', () => {
  render(<PlanSteps steps={steps} rows={[row(0, 'building')]} isWaiting />);
  expect(screen.getByRole('button', { name: /TEST-title-1/ })).toHaveTextContent('queued');
});

it('does not say that nothing was built while it still reads', async () => {
  showPlan(() => new Promise(() => {}));
  fireEvent.click(await screen.findByRole('tab', { name: 'Build result' }));
  expect(screen.getByText('Reading the build results…')).toBeInTheDocument();
});

it('says that the build results are old when a later read fails', async () => {
  const read = vi.fn<typeof preparationApi.workSteps>().mockResolvedValueOnce({ rows: [row(1, 'building')] }).mockRejectedValue(new Error('500: TEST'));
  showPlan(read);
  expect(await screen.findByText('building')).toBeInTheDocument();
  FakeSocket.push({ changed: ['TEST-item'] });
  expect(await screen.findByText(/could not be read again, so they can be old/)).toBeInTheDocument();
  expect(detail().getByRole('heading')).toHaveTextContent('TEST-title-2');
});

it.each([['403: ', 'Only an administrator can read the plan.'], ['500: TEST', 'The plan could not be read: 500: TEST']])('says why there is no plan: %s', async (error, words) => {
  showPlan(async () => ({ rows: [] }));
  cleanup();
  vi.mocked(draftApi.workDraft).mockRejectedValue(new Error(error));
  renderPlan();
  expect(await screen.findByText(words)).toBeInTheDocument();
});

it('opens each text as it is stored while the plan is being approved', () => {
  render(<PlanSteps steps={[{ ...steps[0], doneWhen: 'TEST *a*', instruction: 'TEST *b*' }]} rows={[]} isDecision />);
  expect(detail().getByLabelText('Step 1 done when').textContent).toBe('TEST *a*');
  fireEvent.click(tab('Instructions'));
  expect(detail().getByLabelText('Step 1 instructions').textContent).toBe('TEST *b*');
});

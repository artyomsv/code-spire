import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import VerifyChecks from './VerifyChecks';
import { boundChecks } from './boundChecks';
import type { WorkVerification } from './workPreparationApi';

// The tools come from what was approved: the build setup of the repository can have others by now.
const BOUND = boundChecks({ toolNames: { 'test-jdk21': 'TEST JDK 21', 'test-node': 'TEST Node' }, preparation: { verifyCommands: ['TEST-a', 'TEST-b', 'TEST-c'],
  checkImages: [{ base: 'TEST-base', blocks: [{ id: 'test-jdk21' }, { id: 'test-maven' }] }, { base: null, blocks: [] }, { base: 'TEST-base', blocks: [{ id: 'test-node' }] }] } });
const exited = (command: string, exitCode: number | null, wallMillis = 1200) => ({ command, exitCode, wallMillis, outputTail: `TEST-output of ${command}` });

function show(outcome: WorkVerification['outcome'], reason: string | null, checks: WorkVerification['checks'], bound = BOUND) {
  cleanup();
  render(<VerifyChecks verification={{ attemptId: 'TEST', head: 'b'.repeat(40), outcome, reason, checks }} bound={bound} />);
  return screen.queryAllByRole('row').slice(1).map(row => within(row).getAllByRole('cell').map(cell => cell.textContent));
}

it('names the tools beside each command, shows the checks that the failure stopped, and opens the output of the failure', () => {
  expect(show('FAILED', 'check_failed', [exited('TEST-a', 1)])).toEqual([
    ['TEST-aTEST-output of TEST-a', 'TEST JDK 21test-maven', 'Failedexit 1 · 1.2 s'], ['TEST-b', 'agent image', 'Did not run'], ['TEST-c', 'TEST Node', 'Did not run']]);
  expect(screen.queryByRole('button', { name: 'TEST-b' })).toBeNull();
  const failed = screen.getByRole('button', { name: 'TEST-a' });
  expect(failed).toHaveAttribute('aria-expanded', 'true');
  fireEvent.click(failed);
  expect(screen.queryByText('TEST-output of TEST-a')).toBeNull();
});

it('leaves the output of every other check closed until it is opened', () => {
  show('FAILED', 'check_failed', [exited('TEST-a', 0), exited('TEST-b', 1)]);
  expect(screen.queryByText('TEST-output of TEST-a')).toBeNull();
  expect(screen.getByText('TEST-output of TEST-b')).toBeInTheDocument();
  show('UNVERIFIED', 'tool_missing', [exited('TEST-a', 127)]);
  expect(screen.queryByText('TEST-output of TEST-a')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'TEST-a' }));
  expect(screen.getByText('TEST-output of TEST-a')).toBeInTheDocument();
});

it('shows every check when no image could be made, and says of none that it passed', () => {
  expect(show('UNVERIFIED', 'check_image_unavailable', []).map(cells => cells[2])).toEqual(['Did not run', 'Did not run', 'Did not run']);
});

it('does not say that a check did not run when nobody knows', () => {
  expect(show('UNVERIFIED', 'verify_could_not_run', []).map(cells => cells[2])).toEqual(['No result', 'No result', 'No result']);
});

// A node that is drained ends a check that ran for minutes: it has a time and an output, and no exit code.
it('never says "Did not run" of a check that ran and was lost', () => {
  expect(show('UNVERIFIED', 'verify_could_not_run', [exited('TEST-a', null)]).map(cells => cells[2])).toEqual(['No result1.2 s', 'No result', 'No result']);
  // Its pod was gone, so there is no time either.
  expect(show('UNVERIFIED', 'verify_could_not_run', [exited('TEST-a', null, 0)]).map(cells => cells[2])).toEqual(['No result', 'No result', 'No result']);
  expect(show('UNVERIFIED', 'TEST-other-reason', [exited('TEST-a', null)])[0][2]).toBe('No result1.2 s');
});

it('tells a missing tool and a stopped check from a failed one', () => {
  expect(show('UNVERIFIED', 'tool_missing', [exited('TEST-a', 0), exited('TEST-b', 127)]).map(cells => cells[2])).toEqual([
    'Passedexit 0 · 1.2 s', 'Tool missingexit 127 · 1.2 s', 'Did not run']);
  expect(show('UNVERIFIED', 'timed_out', [exited('TEST-a', null), exited('TEST-b', null, 0)]).map(cells => cells[2])).toEqual(['Stopped1.2 s', 'Did not run', 'Did not run']);
});

it('claims no tools for a result of other commands', () => {
  expect(show('PASSED', null, [exited('TEST-other', 0)])).toEqual([['TEST-other', 'Passedexit 0 · 1.2 s']]);
});

it('shows nothing when there is no check', () => {
  expect(show('UNVERIFIED', 'no_checks_declared', [], [])).toEqual([]);
  expect(screen.queryByRole('table')).toBeNull();
});

import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import type { HarnessSignInView } from '../api';
import HarnessSubscriptionSignIn from './HarnessSubscriptionSignIn';

afterEach(cleanup);
beforeEach(() => { vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(null); });

function signIn(over: Partial<HarnessSignInView> = {}): HarnessSignInView {
  return {
    id: 'TEST-sign-in', label: 'TEST-factory-seat', harness: 'codex', state: 'PENDING',
    verificationUri: null, userCode: null, expiresAt: null, reason: null, credentialId: null, ...over,
  };
}

const prompted = () => signIn({
  state: 'PROMPTED', verificationUri: 'https://auth.example.test/device', userCode: 'ABCD-12345',
  expiresAt: new Date(Date.now() + 14 * 60 * 1000).toISOString(),
});

// The whole point of part F: an operator never opens a terminal. They type a name, press a button, and
// the screen tells them where to go and what to type there.
it('shows the link and the code the operator must use', async () => {
  vi.spyOn(api, 'startHarnessSignIn').mockResolvedValue(prompted());
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'TEST-factory-seat' } });
  fireEvent.click(screen.getByRole('button', { name: 'Start sign-in' }));

  const link = await screen.findByRole('link', { name: 'https://auth.example.test/device' });
  expect(link).toHaveAttribute('href', 'https://auth.example.test/device');
  // A new tab, and no referrer or opener handed to whatever is on the other side.
  expect(link).toHaveAttribute('rel', expect.stringContaining('noopener'));
  expect(screen.getByLabelText('One-time code')).toHaveTextContent('ABCD-12345');
  expect(screen.getByText(/^The code expires in \d+m \d{2}s\./)).toBeInTheDocument();
  await waitFor(() => expect(api.startHarnessSignIn).toHaveBeenCalledWith('TEST-factory-seat', 'codex'));
});

it('cannot start without a name, so a refusal later names something findable', async () => {
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);
  await act(async () => { });

  expect(screen.getByRole('button', { name: 'Start sign-in' })).toBeDisabled();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '   ' } });
  expect(screen.getByRole('button', { name: 'Start sign-in' })).toBeDisabled();
});

// A rule that stopped it is a sentence, never a status code or a vendor message.
it('names the rule that stopped a sign-in', async () => {
  vi.spyOn(api, 'startHarnessSignIn').mockRejectedValue(new Error('sign_in_already_running'));
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'TEST-seat' } });
  fireEvent.click(screen.getByRole('button', { name: 'Start sign-in' }));

  expect(await screen.findByRole('alert')).toHaveTextContent(/already open/);
});

it('says plainly when a sign-in came back as an API key', async () => {
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(
    signIn({ state: 'FAILED', reason: 'sign_in_wrong_mode' }));
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);

  expect(await screen.findByRole('alert')).toHaveTextContent(/API key, not a subscription/);
  expect(screen.getByRole('button', { name: 'Start again' })).toBeInTheDocument();
});

// A reopened screen must find the sign-in already running. Starting a second puts two codes in front
// of one person, and only one of them can ever work.
it('picks up a sign-in that is already in flight instead of starting another', async () => {
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(prompted());
  const start = vi.spyOn(api, 'startHarnessSignIn');
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);

  expect(await screen.findByLabelText('One-time code')).toHaveTextContent('ABCD-12345');
  expect(start).not.toHaveBeenCalled();
});

it('tells the pool when a sign-in finished, by the name the operator gave it and the seat it reached', async () => {
  vi.useFakeTimers();
  try {
    vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(prompted());
    vi.spyOn(api, 'fetchHarnessSignIn').mockResolvedValue(
      signIn({ state: 'COMPLETE', credentialId: 'TEST-credential' }));
    const done = vi.fn();
    render(<HarnessSubscriptionSignIn harness="codex" done={done} />);
    await act(async () => { });

    await act(async () => { vi.advanceTimersByTime(2000); });
    await act(async () => { });

    expect(done).toHaveBeenCalledWith('TEST-factory-seat', 'TEST-credential');
  } finally { vi.useRealTimers(); }
});

it('stops a sign-in the operator gave up on', async () => {
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(prompted());
  const cancel = vi.spyOn(api, 'cancelHarnessSignIn').mockResolvedValue(undefined);
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);

  fireEvent.click(await screen.findByRole('button', { name: 'Cancel sign-in' }));

  await waitFor(() => expect(cancel).toHaveBeenCalledWith('TEST-sign-in'));
  expect(await screen.findByRole('button', { name: 'Start sign-in' })).toBeInTheDocument();
});

function watchOne(over: Partial<HarnessSignInView>) {
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(signIn(over));
  render(<HarnessSubscriptionSignIn harness="codex" done={() => { }} />);
}

it('says it waits for a run worker when no step is known yet', async () => {
  watchOne({ step: null, stepAt: null });
  expect(await screen.findByText('Waiting for a run worker to take the sign-in')).toBeInTheDocument();
  expect(screen.queryByText(/This takes a few seconds/)).not.toBeInTheDocument();
});

it('ticks earlier steps, shows time on the current one and dims later ones', async () => {
  watchOne({ step: 'SEAL_PASSED', stepAt: new Date(Date.now() - 75 * 1000).toISOString() });
  const items = await screen.findAllByRole('listitem');
  const states = items.map(item => item.getAttribute('data-state'));
  expect(states).toEqual(['done', 'done', 'done', 'current', 'later', 'later', 'later', 'later']);
  expect(items[3]).toHaveTextContent(/Network lock holds \(1m \d{2}s\)/);
  expect(items[0]).toHaveTextContent('Sign-in unit created');
  expect(items[0]).not.toHaveTextContent(/\(\d/);
});

it('reads fine when a runtime reports only the first and the code step', async () => {
  watchOne({ state: 'PROMPTED', step: 'WAITING_FOR_CODE', stepAt: new Date().toISOString(),
    verificationUri: 'https://auth.example.test/device', userCode: 'ABCD-12345',
    expiresAt: new Date(Date.now() + 14 * 60 * 1000).toISOString() });
  const items = await screen.findAllByRole('listitem');
  expect(items[5]).toHaveAttribute('data-state', 'current');
  expect(items[5]).toHaveTextContent('Waiting for the code');
  expect(items[7]).toHaveAttribute('data-state', 'later');
});

it('spins only the current step icon', async () => {
  watchOne({ state: 'PENDING', step: 'TOOL_STARTING', stepAt: new Date().toISOString() });
  const items = await screen.findAllByRole('listitem');
  const spinners = screen.getAllByTestId('step-spinner');
  expect(spinners).toHaveLength(1);
  expect(spinners[0]).toHaveClass('status-icon', 'st-icon-spin');
  expect(items[4]).toContainElement(spinners[0]);
});

it('shows the last steps with their copy', async () => {
  watchOne({ state: 'PROMPTED', step: 'COLLECTING', stepAt: new Date().toISOString() });
  const items = await screen.findAllByRole('listitem');
  expect(items[6]).toHaveTextContent('Waiting for you to approve the code');
  expect(items[6]).toHaveAttribute('data-state', 'done');
  expect(items[7]).toHaveTextContent('Saving the seat');
  expect(items[7]).toHaveAttribute('data-state', 'current');
});

it('shows an unknown step as a neutral line with its raw token', async () => {
  watchOne({ step: 'FROM_THE_FUTURE', stepAt: new Date().toISOString() });
  expect(await screen.findByText('Sign-in step: FROM_THE_FUTURE')).toBeInTheDocument();
  expect(screen.queryAllByRole('listitem')).toHaveLength(0);
});

const NEW_REASONS: Array<[string, RegExp]> = [
  ['worker_lost', /run worker stopped answering/],
  ['worker_stopped', /run worker stopped during the sign-in/],
  ['image_unavailable', /image could not be pulled/],
  ['policy_not_enforced', /network lock did not hold/],
  ['start_window_spent', /took too long to start/],
];

it.each(NEW_REASONS)('names the reason %s in a sentence', async (reason, pattern) => {
  watchOne({ state: 'FAILED', reason });
  expect(await screen.findByRole('alert')).toHaveTextContent(pattern);
  expect(screen.getByRole('button', { name: 'Start again' })).toBeInTheDocument();
});

it('Start again starts a new sign-in under the same name', async () => {
  const start = vi.spyOn(api, 'startHarnessSignIn').mockResolvedValue(signIn({ step: 'UNIT_CREATED' }));
  watchOne({ state: 'FAILED', reason: 'worker_lost' });

  fireEvent.click(await screen.findByRole('button', { name: 'Start again' }));

  await waitFor(() => expect(start).toHaveBeenCalledWith('TEST-factory-seat', 'codex'));
  expect(await screen.findByRole('list', { name: 'Sign-in progress' })).toBeInTheDocument();
});

it('shows why a refused Start again was refused', async () => {
  vi.spyOn(api, 'startHarnessSignIn').mockRejectedValue(new Error('sign_in_already_running'));
  watchOne({ state: 'FAILED', reason: 'worker_lost' });

  fireEvent.click(await screen.findByRole('button', { name: 'Start again' }));

  expect(await screen.findByText(/already open/)).toHaveAttribute('role', 'alert');
});

it('lets the operator rename a sign-in whose name was taken, then start again', async () => {
  const start = vi.spyOn(api, 'startHarnessSignIn').mockResolvedValue(signIn({ step: 'UNIT_CREATED' }));
  watchOne({ state: 'FAILED', reason: 'harness_credential_label_taken' });

  // The empty start form shows first; wait for the failed screen before reading its field.
  await screen.findByRole('button', { name: 'Start again' });
  const name = screen.getByRole('textbox');
  expect(name).toHaveValue('TEST-factory-seat');
  fireEvent.change(name, { target: { value: 'TEST-factory-seat-2' } });
  fireEvent.click(screen.getByRole('button', { name: 'Start again' }));

  await waitFor(() => expect(start).toHaveBeenCalledWith('TEST-factory-seat-2', 'codex'));
});

it('cannot start again with an emptied name', async () => {
  watchOne({ state: 'FAILED', reason: 'harness_credential_label_taken' });

  await screen.findByRole('button', { name: 'Start again' });
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '  ' } });

  expect(screen.getByRole('button', { name: 'Start again' })).toBeDisabled();
});

// An old run worker during the roll prompts without reporting steps; the code is the whole story then.
it('shows the code and no step list when a prompted sign-in has no step', async () => {
  watchOne({ state: 'PROMPTED', step: null, stepAt: null,
    verificationUri: 'https://auth.example.test/device', userCode: 'ABCD-12345',
    expiresAt: new Date(Date.now() + 14 * 60 * 1000).toISOString() });

  expect(await screen.findByLabelText('One-time code')).toHaveTextContent('ABCD-12345');
  expect(screen.queryByText('Waiting for a run worker to take the sign-in')).not.toBeInTheDocument();
  expect(screen.queryByRole('list', { name: 'Sign-in progress' })).not.toBeInTheDocument();
});

it('a double click on Start again starts once', async () => {
  const start = vi.spyOn(api, 'startHarnessSignIn').mockResolvedValue(signIn({ step: 'UNIT_CREATED' }));
  watchOne({ state: 'FAILED', reason: 'worker_lost' });

  const button = await screen.findByRole('button', { name: 'Start again' });
  fireEvent.click(button);
  fireEvent.click(button);

  await screen.findByRole('list', { name: 'Sign-in progress' });
  expect(start).toHaveBeenCalledTimes(1);
});

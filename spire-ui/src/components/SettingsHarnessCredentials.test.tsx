import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import * as usageApi from '../usageApi';
import * as liveCache from '../liveCache';
import { queryWrapper } from '../test/queryWrapper';
import type { HarnessCredentialView } from '../api';
import SettingsHarnessCredentials from './SettingsHarnessCredentials';

/**
 * The pool's two exhaustion states are the point of this screen.
 *
 * <p>A rate limit is a promise that capacity returns; a rejection is an answer that it will not, and
 * retrying it burns one request per run to learn nothing. The pool keeps them apart in its schema, and
 * until now an operator could see neither: members were added with `curl` and their state only existed
 * in the database. A screen that rendered both as "unavailable" would put the distinction back where
 * it was.
 */
const member = (over: Partial<HarnessCredentialView> = {}): HarnessCredentialView => ({
  id: 'TEST-credential-1', label: 'TEST-seat', type: 'codex', baseUrl: '', authMode: 'SUBSCRIPTION', identified: true,
  enabled: true, rateLimitedUntil: null, rejectedAt: null, lastUsedAt: '1970-01-01T00:00:00Z', ...over,
});

const row = async (label: string) => (await screen.findByText(label)).closest('tr') as HTMLElement;

beforeEach(() => {
  vi.restoreAllMocks();
  vi.spyOn(api, 'fetchHarnessCredentials').mockResolvedValue([member()]);
  vi.spyOn(api, 'disableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'enableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'clearHarnessCredentialRejection').mockResolvedValue(undefined);
  vi.spyOn(api, 'restHarnessCredential').mockResolvedValue(undefined);
});

it('shows the pool at once when the page opens again', async () => {
  const wrapper = queryWrapper();
  const first = render(<SettingsHarnessCredentials />, { wrapper });
  expect(await screen.findByText('TEST-seat')).toBeInTheDocument();
  first.unmount();
  vi.mocked(api.fetchHarnessCredentials).mockReturnValue(new Promise(() => {}));
  render(<SettingsHarnessCredentials />, { wrapper });
  expect(screen.getByText('TEST-seat')).toBeInTheDocument();
});

it('tells a resting seat apart from a refused one, and offers the action each needs', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-resting', label: 'TEST-resting', rateLimitedUntil: '2099-01-01T00:00:00Z' }),
    member({ id: 'TEST-rejected', label: 'TEST-rejected', rejectedAt: '2026-09-16T09:00:00Z' }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  const resting = await row('TEST-resting');
  expect(within(resting).getByText('Resting')).toBeInTheDocument();
  expect(within(resting).queryByRole('button', { name: 'Try again' })).toBeNull();

  const rejected = await row('TEST-rejected');
  expect(within(rejected).getByText('Sign in again')).toBeInTheDocument();
  // Only a person clears a rejection: a seat that was refused will be refused again.
  expect(within(rejected).getByRole('button', { name: 'Try again' })).toBeEnabled();
  expect(within(rejected).queryByRole('button', { name: 'Rest longer' })).toBeNull();
});

// A signed-in seat reads as a subscription, so it is never mistaken for a key billed per token (M3.5 part F).
it('shows a signed-in seat as a ready subscription', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-seat-free', label: 'TEST-seat-free', type: 'codex', authMode: 'SUBSCRIPTION', identified: true }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  expect(within(await row('TEST-seat-free')).getByText('Ready · subscription')).toBeInTheDocument();
});

// The orchestrator renews a seat; one it could not renew must not read as ready or as a mere refusal.
it('asks for a new sign-in on a seat whose renewal was refused', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-seat-refused', label: 'TEST-seat-refused', type: 'codex', authMode: 'SUBSCRIPTION', identified: true,
      rejectedAt: '2026-10-08T12:00:00Z' }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  const refused = await row('TEST-seat-refused');
  expect(within(refused).getByText('Sign in again')).toBeInTheDocument();
  expect(within(refused).queryByText('Ready · subscription')).toBeNull();
});

it('invalidates the usage read after a credential action', async () => {
  const invalidate = vi.spyOn(liveCache, 'invalidateLive').mockResolvedValue(undefined);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });
  fireEvent.click(within(await row('TEST-seat')).getByRole('button', { name: 'Switch off' }));
  await waitFor(() => expect(invalidate).toHaveBeenCalledWith(expect.anything(), usageApi.usageKey));
});

it('switches a member off and back on, and says which one changed', async () => {
  // The list is read again after the change, so the second answer is the switched-off row.
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValueOnce([member()]).mockResolvedValue([member({ enabled: false })]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });
  fireEvent.click(within(await row('TEST-seat')).getByRole('button', { name: 'Switch off' }));
  await waitFor(() => expect(api.disableHarnessCredential).toHaveBeenCalledWith('TEST-credential-1'));
  expect(await screen.findByText(/TEST-seat is switched off/)).toBeInTheDocument();

  fireEvent.click(await screen.findByRole('button', { name: 'Switch on' }));
  await waitFor(() => expect(api.enableHarnessCredential).toHaveBeenCalledWith('TEST-credential-1'));
});

it('lists seats only: an API key is on its provider\'s card', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member(), member({ id: 'TEST-api-key', label: 'TEST-api-key', type: 'openai', authMode: 'API_KEY' }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  expect(await screen.findByText('TEST-seat')).toBeInTheDocument();
  expect(screen.queryByText('TEST-api-key')).toBeNull();
  expect(screen.queryByRole('button', { name: /API key/ })).toBeNull();
});

it('says plainly when no seat is signed in, and what pays then', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });
  expect(await screen.findByText('No seat yet')).toBeInTheDocument();
  expect(screen.getByText(/paid with an API key only/)).toBeInTheDocument();
});

it('shows the server refusal rather than a status line', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockRejectedValue(new Error('Failed to load the harness credential pool'));
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });
  expect(await screen.findByRole('alert')).toHaveTextContent('Failed to load the harness credential pool');
});

// A seat whose account is unknown could be a second seat on one account; no build uses it.
it('asks for a new sign-in on a seat whose account is unknown', async () => {
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-seat-old', label: 'TEST-seat-old', type: 'codex', authMode: 'SUBSCRIPTION', identified: false }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  expect(within(await row('TEST-seat-old')).getByText('Sign in again')).toBeInTheDocument();
});

it('says why a second seat of one account cannot be switched back on', async () => {
  vi.mocked(api.enableHarnessCredential).mockRejectedValue(new Error('Failed to switch the credential on: subscription_account_taken'));
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-seat-off', label: 'TEST-seat-off', type: 'codex', authMode: 'SUBSCRIPTION', enabled: false, identified: true }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  fireEvent.click(within(await row('TEST-seat-off')).getByRole('button', { name: 'Switch on' }));

  expect(await screen.findByText('Another seat is already signed in to this account. Switch that one off first.')).toBeInTheDocument();
});

// Switching off kept the key or the sign-in stored for ever; Delete erases it (feedback, 2026-09-27).
it('deletes a switched-off member only after the operator confirms, and never one still on', async () => {
  const remove = vi.spyOn(api, 'deleteHarnessCredential').mockResolvedValue('ERASED');
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue([
    member({ id: 'TEST-off', label: 'TEST-off', enabled: false }),
    member({ id: 'TEST-on', label: 'TEST-on' }),
  ]);
  render(<SettingsHarnessCredentials />, { wrapper: queryWrapper() });

  expect(within(await row('TEST-on')).queryByRole('button', { name: 'Delete' })).toBeNull();
  fireEvent.click(within(await row('TEST-off')).getByRole('button', { name: 'Delete' }));
  expect(remove).not.toHaveBeenCalled();
  fireEvent.click(within(await row('TEST-off')).getByRole('button', { name: 'Delete it' }));

  await waitFor(() => expect(remove).toHaveBeenCalledWith('TEST-off'));
  expect(await screen.findByText('TEST-off is deleted. Runs that used it still show its name; its secret is erased.')).toBeInTheDocument();
});

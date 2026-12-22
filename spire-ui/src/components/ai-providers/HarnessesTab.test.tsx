import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as liveCache from '../../liveCache';
import { queryWrapper, renderWithQuery } from '../../test/queryWrapper';
import { poolSeat } from '../../test/seatFixtures';
import * as usageApi from '../../usageApi';
import { seat as usageSeat, usage } from '../dashboard/dashboardTestData';
import HarnessesTab from './HarnessesTab';

const row = async (label: string) =>
  within((await screen.findByRole('rowheader', { name: label })).closest('tr') as HTMLElement);
const button = (name: string) => screen.getByRole('button', { name });
const serveSeats = (...seats: api.HarnessCredentialView[]) => vi.mocked(api.fetchHarnessCredentials).mockResolvedValue(seats);
const fiveHours = (percent: number, resetAfterSeconds = 7200) => ({ observedAt: new Date().toISOString(), numbers: {
  'x-codex-primary-used-percent': percent, 'x-codex-primary-window-minutes': 300,
  'x-codex-primary-reset-after-seconds': resetAfterSeconds } });

beforeEach(() => {
  vi.spyOn(api, 'fetchHarnessCredentials').mockResolvedValue([poolSeat()]);
  vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(usage({ seats: [] }));
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(null);
  vi.spyOn(api, 'disableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'enableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'clearHarnessCredentialRejection').mockResolvedValue(undefined);
  vi.spyOn(api, 'restHarnessCredential').mockResolvedValue(undefined);
});

afterEach(() => { vi.useRealTimers(); });

describe('HarnessesTab — the seats', () => {
  it('gives every column a header and lists seats only: an API key is on its provider\'s card', async () => {
    serveSeats(poolSeat(), poolSeat({ id: 'TEST-api-key', label: 'TEST-api-key', type: 'openai', authMode: 'API_KEY' }));
    renderWithQuery(<HarnessesTab />);

    await row('TEST-seat');
    expect(screen.queryByText('TEST-api-key')).toBeNull();
    expect(screen.getAllByRole('columnheader').map(header => header.textContent))
      .toEqual(['Seat', 'Harness', 'State', 'Reported usage', 'Last used', 'Actions']);
  });

  it('shows the cached seats at once, and deletes only after this visit\'s read', async () => {
    serveSeats(poolSeat({ enabled: false }));
    const wrapper = queryWrapper();
    const first = render(<HarnessesTab />, { wrapper });
    await row('TEST-seat');
    expect(button('Delete TEST-seat')).toBeEnabled();
    first.unmount();

    let answer: (seats: api.HarnessCredentialView[]) => void = () => {};
    vi.mocked(api.fetchHarnessCredentials).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    render(<HarnessesTab />, { wrapper });
    expect(button('Delete TEST-seat')).toBeDisabled();
    answer([poolSeat({ enabled: false })]);
    await waitFor(() => expect(button('Delete TEST-seat')).toBeEnabled());
  });

  it('says plainly when no seat is signed in, and that no API key pays instead', async () => {
    serveSeats();
    renderWithQuery(<HarnessesTab />);
    expect(await screen.findByText('No seat yet')).toBeInTheDocument();
    expect(screen.getByText(/set to pay with a subscription are refused until you sign one in/)).toBeInTheDocument();
  });

  it('shows a failed read as an error, never as an empty list, and reads again on Retry', async () => {
    vi.mocked(api.fetchHarnessCredentials).mockRejectedValueOnce(new Error('TEST-pool down'));
    renderWithQuery(<HarnessesTab />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the seats: TEST-pool down');
    expect(screen.queryByText('No seat yet')).toBeNull();
    expect(screen.queryByRole('table')).toBeNull();

    fireEvent.click(button('Retry loading the seats'));
    await row('TEST-seat');
    expect(screen.queryByRole('alert')).toBeNull();
  });
});

describe('HarnessesTab — the usage', () => {
  it('matches a report to its seat by id, not by label', async () => {
    serveSeats(poolSeat({ id: 'TEST-a', label: 'TEST-first' }), poolSeat({ id: 'TEST-b', label: 'TEST-second' }));
    // The labels are crossed: a seat may have been renamed or replaced since the other read.
    vi.mocked(usageApi.fetchUsage).mockResolvedValue(usage({ seats: [
      usageSeat({ id: 'TEST-b', label: 'TEST-first', usage: fiveHours(20) }),
      usageSeat({ id: 'TEST-a', label: 'TEST-second', usage: fiveHours(10) }),
    ] }));
    renderWithQuery(<HarnessesTab />);

    expect(await (await row('TEST-first')).findByText('10 % used')).toBeInTheDocument();
    expect((await row('TEST-second')).getByText('20 % used')).toBeInTheDocument();
  });

  it('shows a failed usage read as its own error and keeps the seat\'s actions working', async () => {
    vi.mocked(usageApi.fetchUsage).mockRejectedValue(new Error('TEST-usage down'));
    renderWithQuery(<HarnessesTab />);

    expect(await screen.findByText(/Could not load the usage: TEST-usage down/)).toBeInTheDocument();
    const seat = await row('TEST-seat');
    expect(seat.getByText('—')).toBeInTheDocument();
    expect(seat.queryByText('No limits reported yet')).toBeNull();
    expect(button('Sign in again: TEST-seat')).toBeEnabled();
    fireEvent.click(button('Switch off TEST-seat'));
    expect(await screen.findByText('TEST-seat is switched off.')).toBeInTheDocument();
    expect(api.disableHarnessCredential).toHaveBeenCalledWith('TEST-seat-1');
  });

  it('shows the seats and their actions while the usage is still loading', async () => {
    vi.mocked(usageApi.fetchUsage).mockReturnValue(new Promise(() => {}));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    expect(screen.getByText('Loading the usage…')).toBeInTheDocument();
    expect(button('Switch off TEST-seat')).toBeEnabled();
  });

  it('drops a percentage when its window resets while the page is open', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(usageApi.fetchUsage).mockResolvedValue(
      usage({ seats: [usageSeat({ id: 'TEST-seat-1', usage: fiveHours(40, 3600) })] }));
    renderWithQuery(<HarnessesTab />);
    expect(await screen.findByText('40 % used')).toBeInTheDocument();

    act(() => { vi.advanceTimersByTime(3_660_000); });

    expect(screen.getByText('reset passed')).toBeInTheDocument();
    expect(screen.queryByText('40 % used')).toBeNull();
    expect(usageApi.fetchUsage).toHaveBeenCalledTimes(1);
  });
});

describe('HarnessesTab — actions', () => {
  it('switches a seat off and back on, and says which one changed', async () => {
    // The list is read again after the change, so the second answer is the switched-off row.
    vi.mocked(api.fetchHarnessCredentials).mockResolvedValueOnce([poolSeat()]).mockResolvedValue([poolSeat({ enabled: false })]);
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Switch off TEST-seat'));
    expect(await screen.findByText('TEST-seat is switched off.')).toBeInTheDocument();
    expect(api.disableHarnessCredential).toHaveBeenCalledWith('TEST-seat-1');

    fireEvent.click(await screen.findByRole('button', { name: 'Switch on TEST-seat' }));
    expect(await screen.findByText('TEST-seat is back in the pool.')).toBeInTheDocument();
    expect(api.enableHarnessCredential).toHaveBeenCalledWith('TEST-seat-1');
  });

  it('tries a refused seat again and rests a resting one longer', async () => {
    serveSeats(poolSeat({ id: 'TEST-refused', label: 'TEST-refused', rejectedAt: '1970-01-01T00:00:00Z' }),
      poolSeat({ id: 'TEST-resting', label: 'TEST-resting', rateLimitedUntil: '2099-01-01T00:00:00Z' }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-refused');
    fireEvent.click(button('Try again: TEST-refused'));
    expect(await screen.findByText(/^TEST-refused may be tried again\./)).toBeInTheDocument();
    expect(api.clearHarnessCredentialRejection).toHaveBeenCalledWith('TEST-refused');

    fireEvent.click(button('Rest longer: TEST-resting'));
    expect(await screen.findByText('TEST-resting is resting.')).toBeInTheDocument();
    expect(api.restHarnessCredential).toHaveBeenCalledWith('TEST-resting');
  });

  it('re-reads the seats and the usage after an action', async () => {
    const invalidate = vi.spyOn(liveCache, 'invalidateLive').mockResolvedValue(undefined);
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Switch off TEST-seat'));
    await waitFor(() => expect(invalidate.mock.calls.map(([, key]) => key))
      .toEqual([api.harnessCredentialsKey, usageApi.usageKey]));
  });

  it('says why a second seat of one account cannot be switched back on', async () => {
    vi.mocked(api.enableHarnessCredential).mockRejectedValue(
      new Error('Failed to switch the credential on: subscription_account_taken'));
    serveSeats(poolSeat({ enabled: false }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Switch on TEST-seat'));
    expect(await screen.findByRole('alert'))
      .toHaveTextContent('Another seat is already signed in to this account. Switch that one off first.');
  });

  it('deletes a switched-off seat only after the operator confirms, and never one still on', async () => {
    const remove = vi.spyOn(api, 'deleteHarnessCredential').mockResolvedValue('ERASED');
    serveSeats(poolSeat({ id: 'TEST-off', label: 'TEST-off', enabled: false }), poolSeat({ id: 'TEST-on', label: 'TEST-on' }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-off');

    expect(screen.queryByRole('button', { name: 'Delete TEST-on' })).toBeNull();
    fireEvent.click(button('Delete TEST-off'));
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveTextContent('Delete “TEST-off”?');
    expect(dialog).toHaveTextContent('Its stored sign-in is erased for good.');
    expect(remove).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));

    expect(await screen.findByText('TEST-off is deleted. Runs that used it still show its name; its secret is erased.'))
      .toBeInTheDocument();
    expect(remove).toHaveBeenCalledWith('TEST-off');
  });

  it('says a refused delete in words about a seat', async () => {
    vi.spyOn(api, 'deleteHarnessCredential').mockRejectedValue(new Error('harness_credential_still_on'));
    serveSeats(poolSeat({ enabled: false }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Delete TEST-seat'));
    fireEvent.click(button('Delete'));
    expect(await screen.findByRole('alert')).toHaveTextContent('Switch the seat off before you delete it.');
  });
});

describe('HarnessesTab — sign-in', () => {
  const signIn = (over: Partial<api.HarnessSignInView>): api.HarnessSignInView => ({
    id: 'TEST-sign-in', label: 'TEST-new', harness: 'codex', state: 'PENDING', verificationUri: null, userCode: null,
    expiresAt: null, reason: null, credentialId: null, ...over,
  });

  /** Types a name in the open panel, starts, and lets the next poll find the sign-in complete. */
  async function complete(seatId: string) {
    vi.spyOn(api, 'startHarnessSignIn').mockResolvedValue(signIn({}));
    vi.spyOn(api, 'fetchHarnessSignIn').mockResolvedValue(signIn({ state: 'COMPLETE', credentialId: seatId }));
    const panel = within(await screen.findByRole('dialog', { name: 'Sign in with a Codex subscription' }));
    fireEvent.change(panel.getByRole('textbox'), { target: { value: 'TEST-new' } });
    fireEvent.click(panel.getByRole('button', { name: 'Start sign-in' }));
    await panel.findByRole('button', { name: 'Cancel sign-in' });
    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });
  }

  it('signs a new Codex seat in, closes the panel and reads the seats again', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    serveSeats();
    renderWithQuery(<HarnessesTab />);
    await screen.findByText('No seat yet');
    serveSeats(poolSeat({ id: 'TEST-seat-new', label: 'TEST-new' }));
    fireEvent.click(button('Sign in a seat'));
    await complete('TEST-seat-new');

    expect(await screen.findByText('Saved TEST-new. Reviews and builds set to pay with a subscription can use it now.'))
      .toBeInTheDocument();
    expect(api.startHarnessSignIn).toHaveBeenCalledWith('TEST-new', 'codex');
    expect(screen.queryByRole('dialog')).toBeNull();
    await row('TEST-new');
  });

  it('names the seat a second sign-in renewed, not the name typed for it, and does not say that it can be used', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    serveSeats(poolSeat({ rateLimitedUntil: '2099-01-01T00:00:00Z' }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Sign in again: TEST-seat'));
    expect(screen.getByText(/^Sign in to the account of TEST-seat to renew that seat\./)).toBeInTheDocument();
    await complete('TEST-seat-1');

    // The whole message: the seat still rests, so nothing may follow it.
    expect(await screen.findByText('TEST-seat is renewed.')).toBeInTheDocument();
    expect(screen.queryByText(/^Saved TEST-new/)).toBeNull();
  });

  // The account decides, not the button: either way in can reach either kind of seat.
  it('says "renewed" of a known account signed in as a new seat, and "saved" of another account', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Sign in a seat'));
    await complete('TEST-seat-1');
    expect(await screen.findByText(/^TEST-seat is renewed\./)).toBeInTheDocument();

    fireEvent.click(button('Sign in again: TEST-seat'));
    await complete('TEST-seat-other');
    expect(await screen.findByText(/^Saved TEST-new\./)).toBeInTheDocument();
  });

  it('claims neither when the seats could not be read', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(api.fetchHarnessCredentials).mockRejectedValue(new Error('TEST-pool down'));
    renderWithQuery(<HarnessesTab />);
    await screen.findByRole('alert');
    fireEvent.click(button('Sign in a seat'));
    await complete('TEST-seat-1');
    expect(await screen.findByText('The sign-in is saved.')).toBeInTheDocument();
  });

  it('says that a seat of an unknown account is not renewed but replaced by a new one', async () => {
    serveSeats(poolSeat({ identified: false }));
    renderWithQuery(<HarnessesTab />);
    await row('TEST-seat');
    fireEvent.click(button('Sign in again: TEST-seat'));
    expect(await screen.findByText(/^The account of TEST-seat is unknown, so this sign-in is saved as a new seat\./))
      .toBeInTheDocument();
  });
});

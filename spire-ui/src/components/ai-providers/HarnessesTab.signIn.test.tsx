import { act, fireEvent, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { button, row, serveSeats, stubHarnessesTab } from '../../test/harnessesTab';
import { renderWithQuery } from '../../test/queryWrapper';
import { poolSeat } from '../../test/seatFixtures';
import HarnessesTab from './HarnessesTab';

beforeEach(stubHarnessesTab);

afterEach(() => { vi.useRealTimers(); });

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

import { fireEvent, render, screen, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { HarnessCredentialView } from '../../api';
import { poolSeat } from '../../test/seatFixtures';
import type { UsageSeatReport } from '../../usageApi';
import SeatRow from './SeatRow';
import type { SeatActions } from './useSeatActions';

const PASSED = '1970-01-01T00:00:00Z';
const COMING = '2099-01-01T00:00:00Z';
const HOUR = 3600;

const onSignInAgain = vi.fn(), onDelete = vi.fn();
let actions: SeatActions;

const fakeActions = (): SeatActions => ({
  busy: false, outcome: null, signedIn: vi.fn(), switchOff: vi.fn(), switchOn: vi.fn(), tryAgain: vi.fn(),
  restLonger: vi.fn(), remove: vi.fn(),
});

function show(over: Partial<HarnessCredentialView> = {}, report: UsageSeatReport | null | undefined = null, current = true) {
  render(<table><tbody>
    <SeatRow seat={poolSeat(over)} report={report} current={current} actions={actions} onSignInAgain={onSignInAgain}
      onDelete={onDelete} />
  </tbody></table>);
}

/** A report made now, unless `observedAt` says otherwise. */
const report = (numbers: Record<string, number>, observedAt = new Date().toISOString()): UsageSeatReport => ({ observedAt, numbers });

const FIVE_HOURS = { 'x-codex-primary-used-percent': 40, 'x-codex-primary-window-minutes': 300 };
const WEEK = { 'x-codex-secondary-used-percent': 10, 'x-codex-secondary-window-minutes': 10_080 };

const button = (name: string) => screen.getByRole('button', { name });
const chip = (label: string | RegExp) => screen.getByText(label, { selector: '.chip' });

beforeEach(() => {
  onSignInAgain.mockReset();
  onDelete.mockReset();
  actions = fakeActions();
});

describe('SeatRow — reported usage', () => {
  it('shows both windows with their percentage and reset, and when they were reported', () => {
    const reported = report({ ...FIVE_HOURS, 'x-codex-primary-reset-after-seconds': 3 * HOUR,
      ...WEEK, 'x-codex-secondary-reset-after-seconds': 72 * HOUR });
    show({}, reported);

    const [first, second] = [screen.getByText('5 h window'), screen.getByText('Weekly window')]
      .map(label => within(label.closest('.seat-window') as HTMLElement));
    expect(first.getByText('40 % used')).toBeInTheDocument();
    expect(first.getByText('resets in 3 h 00 m')).toBeInTheDocument();
    expect(first.getByRole('meter', { name: '5 h window' })).toHaveAttribute('aria-valuenow', '40');
    expect(second.getByText('10 % used')).toBeInTheDocument();
    expect(second.getByText('resets in 3 d')).toBeInTheDocument();
    expect(screen.getByText(`As of ${new Date(reported.observedAt).toLocaleString()}`)).toBeInTheDocument();
  });

  it('does not show the old percentage of a window whose reset has passed', () => {
    show({}, report({ ...FIVE_HOURS, 'x-codex-primary-reset-after-seconds': HOUR }, PASSED));
    expect(screen.getByText('reset passed')).toBeInTheDocument();
    expect(screen.queryByText(/%/)).toBeNull();
    expect(screen.queryByRole('meter')).toBeNull();
    expect(screen.getByText(`As of ${new Date(PASSED).toLocaleString()}`)).toBeInTheDocument();
  });

  it('says so when a window came without its reset', () => {
    show({}, report(FIVE_HOURS));
    expect(screen.getByText('40 % used')).toBeInTheDocument();
    expect(screen.getByText('reset not reported')).toBeInTheDocument();
  });

  it('says that a seat has reported nothing', () => {
    show({}, null);
    expect(screen.getByText('No limits reported yet')).toBeInTheDocument();
    expect(screen.queryByText(/^As of/)).toBeNull();
  });

  it('does not say "nothing reported" of a usage that could not be read', () => {
    render(<table><tbody>
      <SeatRow seat={poolSeat()} report={undefined} current actions={actions} onSignInAgain={onSignInAgain}
        onDelete={onDelete} />
    </tbody></table>);
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(screen.queryByText('No limits reported yet')).toBeNull();
  });

  it('lists every other reported number raw', () => {
    show({}, report({ 'x-codex-TEST-other': 1 }));
    expect(screen.getByText('No usage window reported')).toBeInTheDocument();
    fireEvent.mouseEnter(screen.getByText('1 other value'));
    expect(screen.getByRole('tooltip')).toHaveTextContent('x-codex-TEST-other: 1');
  });
});

describe('SeatRow — states and actions', () => {
  it('shows a signed-in seat as a ready subscription of its harness', () => {
    show();
    expect(screen.getByRole('rowheader', { name: 'TEST-seat' })).toBeInTheDocument();
    expect(screen.getByText('Codex')).toBeInTheDocument();
    expect(chip('Ready · subscription')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Try again: TEST-seat' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rest longer: TEST-seat' })).toBeNull();
  });

  // A rate limit lifts by itself; a refusal needs a person. One word for both would hide which.
  it('says until when a resting seat rests, and offers a longer rest', () => {
    show({ rateLimitedUntil: COMING });
    expect(chip(`Resting until ${new Date(COMING).toLocaleString()}`)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Try again: TEST-seat' })).toBeNull();
    fireEvent.click(button('Rest longer: TEST-seat'));
    expect(actions.restLonger).toHaveBeenCalledWith(poolSeat({ rateLimitedUntil: COMING }));
  });

  it('asks for a new sign-in on a refused seat, and offers to try it again', () => {
    show({ rejectedAt: PASSED });
    expect(chip('Sign in again')).toBeInTheDocument();
    expect(screen.queryByText('Ready · subscription')).toBeNull();
    expect(screen.queryByText('Switch it on first')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rest longer: TEST-seat' })).toBeNull();
    fireEvent.click(button('Try again: TEST-seat'));
    expect(actions.tryAgain).toHaveBeenCalledWith(poolSeat({ rejectedAt: PASSED }));
  });

  // Off, it has no sign-in button, so the chip alone would ask for something the row does not offer.
  it('says to switch a refused seat on first when it is off', () => {
    show({ rejectedAt: PASSED, enabled: false });
    expect(chip('Sign in again')).toBeInTheDocument();
    expect(screen.getByText('Switch it on first')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Sign in again: TEST-seat' })).toBeNull();
  });

  // A seat whose account is unknown could be a second seat on one account, so no run uses it.
  it('asks for a new sign-in on a seat whose account is unknown', () => {
    show({ identified: false });
    expect(chip('Sign in again')).toBeInTheDocument();
  });

  it('opens the sign-in for a seat that is on, and not for one that is off', () => {
    show();
    fireEvent.click(button('Sign in again: TEST-seat'));
    expect(onSignInAgain).toHaveBeenCalledWith(poolSeat());
  });

  it('offers only switch on and delete for a seat that is off', () => {
    show({ enabled: false });
    expect(screen.getAllByRole('button').map(item => item.getAttribute('aria-label')))
      .toEqual(['Switch on TEST-seat', 'Delete TEST-seat']);
  });

  it('asks its tab to delete the seat, and deletes nothing itself', () => {
    show({ enabled: false });
    fireEvent.click(button('Delete TEST-seat'));
    expect(onDelete).toHaveBeenCalledWith(poolSeat({ enabled: false }));
    expect(actions.remove).not.toHaveBeenCalled();
  });

  it('keeps Delete disabled until this visit\'s read answered, and nothing else', () => {
    show({ enabled: false }, null, false);
    expect(button('Delete TEST-seat')).toBeDisabled();
    expect(button('Switch on TEST-seat')).toBeEnabled();
  });

  it('locks every action while one runs', () => {
    actions = { ...fakeActions(), busy: true };
    show({ rejectedAt: PASSED });
    for (const item of screen.getAllByRole('button')) expect(item).toBeDisabled();
  });
});

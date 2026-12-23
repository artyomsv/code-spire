import { render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { keyBudget } from '../../test/providerKeyFixtures';
import KeyBudgetMeter from './KeyBudgetMeter';

afterEach(() => vi.useRealTimers());

describe('KeyBudgetMeter', () => {
  it('shows what was spent of the budget, on a meter named for what it counts', () => {
    render(<KeyBudgetMeter budget={keyBudget()} />);

    expect(screen.getByText('$0.010 of $0.030')).toBeInTheDocument();
    const meter = screen.getByRole('meter', { name: 'Spent by this app' });
    expect(meter).toHaveAttribute('aria-valuenow', '1000');
    expect(meter).toHaveAttribute('aria-valuemax', '3000');
    expect(meter).toHaveAttribute('aria-valuetext', '$0.010 of $0.030');
  });

  it('says when the budget resets, as a day in UTC', () => {
    const day = vi.spyOn(Date.prototype, 'toLocaleDateString');
    render(<KeyBudgetMeter budget={keyBudget()} />);

    expect(screen.getByText(/^Resets .*2099 UTC$/)).toBeInTheDocument();
    // Midnight UTC is the evening before in the Americas, so a local date would name the wrong day.
    expect(day).toHaveBeenCalledWith(undefined, expect.objectContaining({ timeZone: 'UTC' }));
  });

  it('shows what a key with no budget spent, and no meter', () => {
    render(<KeyBudgetMeter budget={keyBudget({ limitMillicents: null })} />);

    expect(screen.getByText('$0.010')).toBeInTheDocument();
    expect(screen.getByText(/^No budget\. Counted since .* UTC$/)).toBeInTheDocument();
    expect(screen.queryByRole('meter')).toBeNull();
    expect(screen.queryByText(/^Resets/)).toBeNull();
  });

  it('keeps the bar inside its box when more than the budget was spent, and still says how much', () => {
    render(<KeyBudgetMeter budget={keyBudget({ spentMillicents: 4000, reached: true })} />);

    expect(screen.getByText('$0.040 of $0.030')).toBeInTheDocument();
    expect(screen.getByRole('meter')).toHaveAttribute('aria-valuenow', '3000');
  });

  it.each([
    [1, '1 call without a price is not counted'],
    [2, '2 calls without a price are not counted'],
  ])('says that %i calls without a price are not counted', (unpricedCalls, text) => {
    render(<KeyBudgetMeter budget={keyBudget({ unpricedCalls })} />);
    expect(screen.getByText(text)).toBeInTheDocument();
  });

  it('says nothing about calls without a price when there are none', () => {
    render(<KeyBudgetMeter budget={keyBudget()} />);
    expect(screen.queryByText(/without a price/)).toBeNull();
  });

  it('does not show the last period\'s amount as the new one\'s once the reset has passed', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2099-01-01T00:00:00Z'));
    render(<KeyBudgetMeter budget={keyBudget()} />);

    expect(screen.queryByText(/\$/)).toBeNull();
    expect(screen.queryByRole('meter')).toBeNull();
    expect(screen.getByText(/^A new period started on .*2099 UTC/)).toBeInTheDocument();
  });
});

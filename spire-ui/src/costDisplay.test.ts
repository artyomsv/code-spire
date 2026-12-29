import { describe, expect, it } from 'vitest';
import type { ReviewSummary, SeatCost } from './api';
import { apiCost, apiTone, reviewCost, reviewSeatPart, runCost, seatCost, shortened } from './costDisplay';
import { reviewSummary } from './test/reviewSummary';

/** A row with a charge: a blank model means none has landed. */
const summary = (over: Partial<ReviewSummary> = {}) => reviewSummary({ model: 'TEST-MODEL', ...over });

const seat = (over: Partial<SeatCost> = {}): SeatCost =>
  ({ seatCalls: 1, apiCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0, ...over });

describe('apiTone', () => {
  it.each([
    [0, 'plain'],
    [500_000, 'plain'],
    [500_001, 'yellow'],
    [2_000_000, 'yellow'],
    [2_000_001, 'orange'],
    [5_000_000, 'orange'],
    [5_000_001, 'red'],
  ])('colours %d millicents %s', (millicents, tone) => {
    expect(apiTone(millicents)).toBe(tone);
  });
});

/**
 * `costMillicents` sums to 0 in three situations that must not read the same on the busiest screen
 * in the app: no charge yet, an asserted UNMETERED zero, and every charge that landed being UNKNOWN.
 */
describe('reviewCost', () => {
  it('reads as no charge at all when no model has ever been charged for this review', () => {
    expect(reviewCost(summary({ model: '' }))).toEqual({ text: '—', title: 'No charges recorded yet', tone: 'plain' });
  });

  it('shows the complete total once a charge has landed and nothing is unpriced', () => {
    expect(reviewCost(summary({ costMillicents: 25_000 }))).toEqual({ text: '$0.250', title: 'Review cost', tone: 'plain' });
  });

  it('colours a real total by its amount', () => {
    expect(reviewCost(summary({ costMillicents: 600_000 })).tone).toBe('yellow');
  });

  it('marks a non-zero total partial, rather than presenting it as complete', () => {
    const cost = reviewCost(summary({ costMillicents: 25_000, unpricedCalls: 1 }));
    expect(cost.text).toBe('$0.250*');
    expect(cost.title).toMatch(/1 call\(s\) could not be priced/i);
  });

  /** A naive formatCost(0) would print "$0.000*", which at a glance reads as "free". Only the dash fits the column. */
  it('reads as a dash and no label when every charge is unknown', () => {
    const cost = reviewCost(summary({ unpricedCalls: 1 }));
    expect(cost.text).toBe('—');
    expect(cost.title).toMatch(/could not be priced/);
  });

  it('shows what a seat review would have cost, in the seat colour', () => {
    expect(reviewCost(summary({ seatCost: seat({ listCostMillicents: 69_000 }) }))).toEqual({
      text: '$0.690',
      title: 'Included in subscription. API price: $0.690',
      tone: 'seat',
    });
  });

  it('never grades a seat price as spend, however high', () => {
    expect(reviewCost(summary({ seatCost: seat({ listCostMillicents: 9_000_000 }) })).tone).toBe('seat');
  });

  it('marks a partly listed seat price partial', () => {
    const cost = reviewCost(summary({ seatCost: seat({ seatCalls: 2, listCostMillicents: 69_000, unlistedSeatCalls: 1 }) }));
    expect(cost.text).toBe('$0.690*');
    expect(cost.tone).toBe('seat');
  });

  it('shows a dash for a seat review with no API price, never a free one', () => {
    const cost = reviewCost(summary({ unpricedCalls: 1, seatCost: seat({ unlistedSeatCalls: 1 }) }));
    expect(cost.text).toBe('—');
    expect(cost.title).toMatch(/Included in subscription/);
  });

  it('shows real spend for a review paid both ways, and the seat part beside it', () => {
    const both = summary({ costMillicents: 600_000, seatCost: seat({ apiCalls: 1, listCostMillicents: 69_000 }) });
    expect(reviewCost(both)).toEqual({ text: '$6.000', title: 'Review cost', tone: 'yellow' });
    expect(reviewSeatPart(both)).toEqual({
      text: '$0.690',
      title: 'Included in subscription. API price: $0.690',
      tone: 'seat',
    });
  });

  it.each<[string, SeatCost | undefined]>([
    ['only a seat paid', seat({ listCostMillicents: 69_000 })],
    ['only an API key paid', seat({ seatCalls: 0, apiCalls: 1 })],
    ['an older server sent no seat figures', undefined],
  ])('has no second price when %s', (_, seatCost) => {
    expect(reviewSeatPart(summary({ costMillicents: 600_000, seatCost }))).toBeNull();
  });

  it('does not call real spend partial because a seat call reported nothing', () => {
    const cost = reviewCost(summary({ costMillicents: 600_000, unpricedCalls: 1, seatCost: seat({ apiCalls: 1, unlistedSeatCalls: 1 }) }));
    expect(cost.text).toBe('$6.000');
  });

  it('marks real spend partial when an API call beside a seat call has no price', () => {
    const cost = reviewCost(summary({ costMillicents: 600_000, unpricedCalls: 1, seatCost: seat({ apiCalls: 2, unpricedApiCalls: 1 }) }));
    expect(cost.text).toBe('$6.000*');
  });

  it('reads an answer with no seat figures from an older server as API cost', () => {
    expect(reviewCost(summary({ costMillicents: 25_000, seatCost: undefined })).text).toBe('$0.250');
  });
});

describe('runCost', () => {
  it('shows a dash for an unknown cost and a real zero as zero', () => {
    expect(runCost({ millicents: null }).text).toBe('—');
    expect(runCost({ millicents: 0 }).text).toBe('$0.000');
  });

  it('shows a seat run at its API price', () => {
    expect(runCost({ millicents: 0 }, { millicents: 69_000 })).toMatchObject({ text: '$0.690', tone: 'seat' });
  });

  it('shows a dash for a seat run with no API price', () => {
    const cost = runCost({ millicents: 0 }, { millicents: null });
    expect(cost.text).toBe('—');
    expect(cost.title).toMatch(/Included in subscription/);
  });
});

describe('shortened', () => {
  it('shortens the amount and keeps the mark of a partial total', () => {
    expect(shortened({ text: '$28.361*', title: 'TEST', tone: 'plain' }, 2_836_100)).toEqual({ text: '$28.36*', title: 'TEST: $28.361', tone: 'plain' });
    expect(shortened({ text: '—', title: 'TEST', tone: 'plain' }, 0)).toEqual({ text: '—', title: 'TEST', tone: 'plain' });
  });

  it('puts the exact amount in the tooltip, in the place of a rounded one', () => {
    expect(shortened(apiCost(500_001, 0, 'TEST'), 500_001)).toMatchObject({ text: '$5.00', title: 'TEST: $5.00001' });
    expect(shortened(seatCost(69_000, 0), 69_000).title).toBe('Included in subscription. API price: $0.69');
  });
});

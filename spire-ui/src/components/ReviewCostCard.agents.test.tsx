import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import ReviewCostCard, { agentOfCallRef } from './ReviewCostCard';
import type { ChargeLineView } from '../api';

const line = (callRef: string): ChargeLineView => ({
  callRef,
  kind: 'REVIEW',
  model: 'TEST-MODEL',
  tokenType: 'INPUT',
  tokens: 1000,
  costMillicents: 250,
  pricingMode: 'METERED',
  pricedAt: '1970-01-01T00:00:00Z',
});

/** Review agents 2b: each separate agent's call is its own charge, named on the card by the agent in its slot. */
describe('ReviewCostCard agents', () => {
  it('labelsAnAgentsCall', () => {
    render(<ReviewCostCard lines={[line('review::TEST-ws/TEST-repo#7|abc#run2@security|REVIEW')]} unpricedCalls={0} />);

    expect(screen.getByText('Review · security')).toBeInTheDocument();
  });

  it('theCombinedCallIsPlainReview', () => {
    render(<ReviewCostCard lines={[line('review::TEST-ws/TEST-repo#7|abc#run2|REVIEW')]} unpricedCalls={0} />);

    expect(screen.getByText('Review')).toBeInTheDocument();
    expect(screen.queryByText(/Review · /)).not.toBeInTheDocument();
  });

  it('aRepositoryWithAtInItsNameIsNotAnAgent', () => {
    expect(agentOfCallRef('review::TEST-ws/TEST@repo#7|abc|REVIEW')).toBeNull();
    expect(agentOfCallRef('review::TEST-ws/TEST@repo#7|abc@migrations|REVIEW')).toBe('migrations');
    expect(agentOfCallRef('CANARY-CALL-1')).toBeNull();
  });
});

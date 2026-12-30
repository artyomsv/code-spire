import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import FactoryOutcome from './FactoryOutcome';
import { policy, source } from './factoryFixtures';
import { readiness } from './factoryModel';

afterEach(cleanup);

// A region that arrives already filled is not announced by every screen reader.
it('says the new answer in the same live region when the setup becomes ready', () => {
  const sources = [source()];
  const unmapped = policy({ mappings: {} });
  const { rerender } = render(<FactoryOutcome ready={readiness(sources, unmapped)} sources={sources} policy={unmapped} />);
  const region = screen.getByRole('status');
  expect(region).toHaveTextContent('Not ready — no ticket can start work');
  expect(region).toHaveTextContent('Map a label in step 4');
  rerender(<FactoryOutcome ready={readiness(sources, policy())} sources={sources} policy={policy()} />);
  expect(screen.getAllByRole('status')).toEqual([region]);
  expect(region).toHaveTextContent('Ready — tickets can start work');
});

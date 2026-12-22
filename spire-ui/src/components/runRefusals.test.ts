import { expect, it } from 'vitest';
import { runRefusal } from './runRefusals';

it('explains a refused internet setting, and nothing else', () => {
  expect(runRefusal('TEST-run: agent_internet_needs_egress_proxy')).toContain('SPIRE_RUN_EGRESS_MODE');
  expect(runRefusal('TEST-another failure')).toBeNull();
  expect(runRefusal(null)).toBeNull();
});

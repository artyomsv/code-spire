import { expect, it } from 'vitest';
import { runRefusal } from './runRefusals';

it('explains a refused internet setting, and nothing else', () => {
  expect(runRefusal('TEST-run: agent_internet_needs_unproxied_docker')).toContain('SPIRE_RUN_CREDENTIAL_PROXY_MODE');
  expect(runRefusal('TEST-another failure')).toBeNull();
  expect(runRefusal(null)).toBeNull();
});

import { expect, it } from 'vitest';
import { runRefusal } from './runRefusals';

it('explains a refused internet setting, and nothing else', () => {
  expect(runRefusal('BAD_COMMAND', 'IllegalArgumentException: agent_internet_needs_egress_proxy')).toContain('SPIRE_RUN_EGRESS_MODE');
  expect(runRefusal('BAD_COMMAND', 'agent_internet_behind_corporate_proxy')).toContain('corporate proxy');
  expect(runRefusal('BAD_COMMAND', 'TEST-another failure')).toBeNull();
  expect(runRefusal('BAD_COMMAND', null)).toBeNull();
});

it('says what to change when an API key has no model proxy, and leaves a fork its own refusal', () => {
  expect(runRefusal('BAD_COMMAND', 'IllegalStateException: credential_proxy_required')).toContain('SPIRE_RUN_CREDENTIAL_PROXY_MODE to ALL');
  expect(runRefusal('BAD_COMMAND', 'IllegalStateException: credential_proxy_required')).toContain('choose another harness');
  expect(runRefusal('BAD_COMMAND', 'IllegalStateException: fork_requires_credential_proxy')).toBeNull();
});

it('says what to do when the run namespace is full, and only then', () => {
  const full = 'could not create the unit of run TEST-run: the API server answered 403 (Forbidden, quota_exceeded)';
  expect(runRefusal('RUNTIME_UNAVAILABLE', full)).toContain('raise the quota');
  expect(runRefusal('RUNTIME_UNAVAILABLE', 'could not create the unit of run TEST-run: the API server answered 403 (Forbidden)')).toBeNull();
  expect(runRefusal('RUNTIME_UNAVAILABLE', 'could not create the unit of run TEST-run: the API server answered 403 (quota_exceeded)')).toContain('raise the quota');
  expect(runRefusal('WORKER_FAILED', `the build's checkpoint was not observed: the publisher pod could not be created: ${full}`)).toContain('raise the quota');
  expect(runRefusal('RUNTIME_UNAVAILABLE', null)).toBeNull();
  expect(runRefusal('AGENT_FAILED', full)).toBeNull();
});

it('leaves a failure that only mentions a refusal as it came', () => {
  expect(runRefusal('BAD_COMMAND', 'IllegalStateException: TEST: credential_proxy_required')).toBeNull();
  expect(runRefusal('BAD_COMMAND', 'credential_proxy_required, TEST')).toBeNull();
  expect(runRefusal('HARNESS_EXIT_NONZERO', 'credential_proxy_required')).toBeNull();
});

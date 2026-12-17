import { expect, it } from 'vitest';
import { agentInternetLabel } from './agentInternet';

it("says the setting in an approver's words", () => {
  expect(agentInternetLabel(null)).toBe('as installed');
  expect(agentInternetLabel(undefined)).toBe('as installed');
  expect(agentInternetLabel({ mode: 'OFF', hosts: [] })).toBe('its model only');
  expect(agentInternetLabel({ mode: 'OPEN', hosts: [] })).toBe('every public site');
  expect(agentInternetLabel({ mode: 'HOSTS', hosts: ['a.example.test', '*.b.example.test'] })).toBe('its model and a.example.test, *.b.example.test');
});

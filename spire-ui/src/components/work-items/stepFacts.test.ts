import { expect, it } from 'vitest';
import { planApprovalOf } from './approvalOf';
import { listParts, saysNothing } from './documentSections';
import { runName, totalTime } from './runGroups';
import { pointsOf } from './sentences';
import { isUnchecked } from './stepWords';
import type { WorkItemRun } from './workItemTypes';

const decided = (sequence: number, gateState: string, generation: number | undefined = 1) =>
  ({ sequence, type: 'GATE_RESOLVED', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', phase: 'plan', gateState, generation });

it('names an approval only while no later decision of the same attempt changed it', () => {
  expect(planApprovalOf({ generation: 1, events: [decided(3, 'APPROVED')] }, undefined)?.sequence).toBe(3);
  expect(planApprovalOf({ generation: 1, events: [decided(3, 'APPROVED'), decided(5, 'REJECTED')] }, undefined)).toBeNull();
  expect(planApprovalOf({ generation: 2, events: [decided(3, 'APPROVED')] }, undefined)).toBeNull();
  expect(planApprovalOf({ generation: 1, events: [{ ...decided(3, 'APPROVED'), generation: undefined }] }, undefined)).toBeNull();
});

it('takes a list apart and loses no text', () => {
  expect(listParts('TEST before\n\n1. one\n   more\n   - inside\n2. two\n\nTEST after')).toEqual(
    { before: 'TEST before\n', items: ['one\nmore\n- inside', 'two'], after: 'TEST after' });
  expect(listParts('TEST no list')).toBeNull();
  expect(listParts('```\n- TEST code\n```')).toBeNull();
});

it.each([['None.', true], ['- none', true], ['', true], ['No open questions', true], ['None of the tests run.', false]])('knows a part with nothing in it: %j', (body, isEmpty) => {
  expect(saysNothing(body)).toBe(isEmpty);
});

it('cuts a paragraph after whole bold words, and never inside them', () => {
  expect(pointsOf('TEST **bold** one. TEST two.')).toEqual(['TEST **bold** one.', 'TEST two.']);
  expect(pointsOf('TEST **bold. Still** one. TEST two.')).toEqual([]);
  expect(pointsOf('- TEST one. TEST two.')).toEqual([]);
});

const run = (startedAt: string | null, endedAt: string | null): WorkItemRun => ({ runId: 'TEST', kind: 'BUILD', cost: { millicents: 0 }, listCost: null, startedAt, endedAt });

it('gives the time in minutes, and a dash while a run is not finished', () => {
  expect(totalTime([run('1970-01-01T00:00:00Z', '1970-01-01T00:00:20Z')])).toBe('under 1 min');
  expect(totalTime([run('1970-01-01T00:00:00Z', '1970-01-01T00:12:03Z')])).toBe('12 min');
  expect(totalTime([run('1970-01-01T00:00:00Z', '1970-01-01T00:12:03Z'), run('1970-01-01T00:00:00Z', null)])).toBe('—');
});

it('names a run by its own part, with its try after the first', () => {
  const id = 'work:TEST:build-0a1b2c3d-0000-4000-8000-000000000000';
  expect(runName(`${id}:1`)).toBe('0a1b2c3d');
  expect(runName(`${id}:2`)).toBe('0a1b2c3d:2');
});

it('knows that nothing checked the newest build of this attempt', () => {
  const event = { sequence: 5, type: 'VERIFY_SKIPPED', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
  const execution = (outcome: 'PASSED' | 'UNVERIFIED') => ({ execution: { runId: 'TEST', head: 'b'.repeat(40), verificationAttempt: 'TEST', pullRequest: null, reviewId: null,
    build: { workItemId: 'TEST', generation: 1, buildAttemptId: 'TEST', preparationBinding: 'a'.repeat(64) },
    verification: { attemptId: 'TEST', head: 'b'.repeat(40), outcome, reason: null, checks: [] } } });
  expect(isUnchecked({ generation: 1, events: [event] })).toBe(true);
  expect(isUnchecked({ generation: 2, events: [event] })).toBe(false);
  // A later build of the same attempt was checked.
  expect(isUnchecked({ generation: 1, events: [event], progress: execution('PASSED') })).toBe(false);
  expect(isUnchecked({ generation: 1, events: [], progress: execution('UNVERIFIED') })).toBe(true);
});

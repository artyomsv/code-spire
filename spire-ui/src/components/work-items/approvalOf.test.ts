import { expect, it } from 'vitest';
import { approvalOf } from './approvalOf';

const at = '1970-01-01T00:00:00Z';
const approved = (phase: string) => ({ sequence: 5, type: 'GATE_RESOLVED', reason: 'TEST', occurredAt: at, generation: 1, phase, gateState: 'APPROVED' });
const written = (sequence: number) => ({ sequence, type: 'DRAFT_ARTIFACT_WRITTEN', reason: 'TEST', occurredAt: at, generation: 1 });

it('gives the approval of a plan only for the text that was approved', () => {
  expect(approvalOf({ generation: 1, events: [written(4), approved('plan')] }, 'plan')?.sequence).toBe(5);
  expect(approvalOf({ generation: 1, events: [written(4), approved('plan'), written(6)] }, 'plan')).toBeNull();
});

// The plan is written after the specification was approved.
it('keeps the approval of a specification when the plan is written', () => {
  expect(approvalOf({ generation: 1, events: [approved('spec'), written(6)] }, 'spec')?.sequence).toBe(5);
});

import { expect, it } from 'vitest';
import { prepared } from './workItemTestFixture';
import { planApprovalOf } from './approvalOf';

const [A, B] = ['a'.repeat(64), 'b'.repeat(64)];
const at = '1970-01-01T00:00:00Z';
const approved = { sequence: 5, type: 'GATE_RESOLVED', reason: 'TEST', occurredAt: at, generation: 1, phase: 'plan', gateState: 'APPROVED', gateArtifact: A };
const written = (sequence: number) => ({ sequence, type: 'DRAFT_ARTIFACT_WRITTEN', reason: 'TEST', occurredAt: at, generation: 1 });

it('gives the approval of a plan only for the text that was approved', () => {
  expect(planApprovalOf({ generation: 1, events: [written(4), approved] }, A)?.sequence).toBe(5);
  expect(planApprovalOf({ generation: 1, events: [written(4), approved, written(6)] }, A)).toBeNull();
});

// The text is read apart from the item, so a new plan can be on the page before its write is in the history.
it('gives no approval to a plan that the history does not know yet', () => {
  expect(planApprovalOf({ generation: 1, events: [written(4), approved] }, B)).toBeNull();
});

it('knows a reused plan by the preparation, because its gate names the preparation', () => {
  const preparation = { ...prepared(), plan: { ...prepared().plan, sha256: B } };
  const events = [{ ...approved, gateArtifact: 'c'.repeat(64) }];
  expect(planApprovalOf({ generation: 1, events, preparation }, B)?.sequence).toBe(5);
  expect(planApprovalOf({ generation: 1, events, preparation }, A)).toBeNull();
});

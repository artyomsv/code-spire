import { expect, it } from 'vitest';
import { standingTitle } from './standingWords';

type Item = Parameters<typeof standingTitle>[0];
const item = (overrides: Partial<Item>): Item => ({ phase: 'review', reason: 'phase_started', workflowStatus: 'active', ...overrides });

it.each([
  [item({}), false, 'The review runs'],
  [item({}), true, 'The review waits for CI'],
  [item({ workflowStatus: 'waiting_approval' }), false, 'Your decision is needed'],
  [item({ workflowStatus: 'awaiting_input' }), false, 'The factory needs you'],
  // What needs a person comes before what CI does.
  [item({ workflowStatus: 'awaiting_input' }), true, 'The factory needs you'],
  [item({ workflowStatus: 'failed' }), false, 'The work failed'],
  [item({ workflowStatus: 'suspended' }), false, 'The work is paused'],
  [item({ phase: 'complete', workflowStatus: 'completed' }), false, 'The work is complete'],
])('%j, waits for CI: %s', (value, isWaiting, title) => {
  expect(standingTitle(value, isWaiting)).toBe(title);
});

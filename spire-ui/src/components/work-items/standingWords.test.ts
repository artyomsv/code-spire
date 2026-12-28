import { expect, it } from 'vitest';
import { standingTitle } from './standingWords';

type Item = Parameters<typeof standingTitle>[0];
const item = (overrides: Partial<Item>): Item => ({ phase: 'review', reason: 'phase_started', workflowStatus: 'active', ...overrides });

it.each<[Item, Parameters<typeof standingTitle>[1], string]>([
  [item({}), undefined, 'The review runs'],
  [item({}), 'reviewing', 'The review runs'],
  [item({}), 'waiting_for_checks', 'The review waits for CI'],
  [item({ workflowStatus: 'waiting_approval' }), undefined, 'Your decision is needed'],
  [item({ workflowStatus: 'awaiting_input' }), undefined, 'The factory needs you'],
  // What needs a person comes before what CI does.
  [item({ workflowStatus: 'awaiting_input' }), 'waiting_for_checks', 'The factory needs you'],
  [item({ workflowStatus: 'failed' }), undefined, 'The work failed'],
  [item({ workflowStatus: 'suspended' }), undefined, 'The work is paused'],
  [item({ phase: 'complete', workflowStatus: 'completed' }), undefined, 'The work is complete'],
])('%j with the review %s', (value, reviewStatus, title) => {
  expect(standingTitle(value, reviewStatus)).toBe(title);
});

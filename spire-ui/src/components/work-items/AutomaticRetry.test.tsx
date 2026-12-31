import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { formatEventTime } from '../../format';
import AutomaticRetry from './AutomaticRetry';
import type { AutomaticRetryView } from './workItemDetailTypes';

afterEach(cleanup);
const AT = '1970-01-01T00:00:00Z';
function show(overrides: Partial<AutomaticRetryView>) {
  render(<AutomaticRetry retry={{ state: 'waiting', waitsFor: [], change: null, at: null, ...overrides }} />);
  return screen.queryByRole('group', { name: 'Automatic try' });
}

it.each([
  ['status', 'If a counted commit status fails with a description, the factory withdraws this approval request and starts one repair.'],
  ['conflict', 'The pull request conflicts with its base branch: the factory starts one repair.'],
  ['base_files', 'The base branch changes a file of this pull request and still conflicts: the factory starts one repair.'],
  ['review', 'The review of this commit passes: the factory asks for the land approval.'],
  ['land', 'The checks pass and nothing blocks the merge: the factory asks for a new land approval.'],
])('says what a wait for %s starts', (name, text) => {
  const note = show({ waitsFor: [name] });
  expect(note).toHaveTextContent('The factory goes on by itself when one of these happens. It looks at a batch of items every 2 minutes, so with many items it can take longer. Until then nothing runs.');
  expect(within(note!).getAllByRole('listitem').map(line => line.textContent)).toEqual([text]);
});

it('says that running work must end first', () => {
  const words = 'Something is still at work on this pull request';
  expect(show({ waitsFor: ['review'], busy: true })).toHaveTextContent(words);
  cleanup();
  expect(show({ waitsFor: ['review'] })).not.toHaveTextContent(words);
});

it('leaves out a value it does not know', () => {
  const note = show({ waitsFor: ['TEST-future', 'review'] });
  expect(within(note!).getAllByRole('listitem')).toHaveLength(1);
  expect(note).not.toHaveTextContent('TEST-future');
});

it('promises nothing when it knows no value it waits for', () => {
  expect(show({ waitsFor: ['TEST-future'] })).toBeNull();
});

it.each(['retry_new_conflict', 'retry_land_conflict'])('says when and why the one repair was used: %s', change => {
  const note = show({ state: 'used', change, at: AT });
  expect(note?.textContent).toBe(`The factory already started one more repair on this commit by itself, on ${formatEventTime(AT)}, `
    + 'because the pull request conflicts with its base branch. It starts no other one on this commit.');
  expect(within(note!).queryByRole('list')).toBeNull();
});

it('explains a repair triggered after review', () => {
  expect(show({ state: 'used', change: 'retry_land_status' })).toHaveTextContent('a commit status failed after review');
});

it('names what can still happen after the repair was used', () => {
  const note = show({ state: 'used', waitsFor: ['review'], change: 'retry_new_conflict', at: AT });
  expect(note).toHaveTextContent('It starts no other one on this commit.');
  expect(within(note!).getByRole('listitem')).toHaveTextContent('the factory asks for the land approval.');
});

it('says so when a limit is used up', () => {
  expect(show({ state: 'limit' })?.textContent).toBe('A limit of this item is used up, so the factory cannot go on by itself.');
});

it('says so when a person must decide', () => {
  expect(show({ state: 'person' })?.textContent).toBe('The factory does not try again by itself. A person must decide.');
});

it.each([null, undefined])('says nothing for %s', retry => {
  const { container } = render(<AutomaticRetry retry={retry} />);
  expect(container).toBeEmptyDOMElement();
});

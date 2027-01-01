import { useState } from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { expect, it, vi } from 'vitest';
import CheckList, { type CheckImagesState } from './CheckList';
import { TEST_TOOLS } from './testTools';
import { entriesOf, type CheckEntry, type ToolOffer } from './toolRules';

interface Options { offers?: ToolOffer[]; images?: CheckImagesState }

/** The list as the form keeps it, and the newest state that it gave back. */
function show(commands: string[], tools: string[][], { offers = TEST_TOOLS, images = 'READY' }: Options = {}) {
  const changed = vi.fn<(checks: CheckEntry[]) => void>();
  function Form() {
    const [checks, setChecks] = useState(() => entriesOf(commands, tools));
    return <CheckList checks={checks} offers={offers} images={images} onChange={next => { changed(next); setChecks(next); }} />;
  }
  render(<MemoryRouter><Form /></MemoryRouter>);
  return { last: () => changed.mock.lastCall![0].map(check => [check.command, ...check.tools]) };
}
const button = (name: string) => screen.getByRole('button', { name });
const press = (name: string) => fireEvent.click(button(name));
const toolsOf = (number: number) => within(screen.getByRole('group', { name: `Tools of check ${number}` }));

it('moves the tools with the command, and keeps the focus on the moved check', () => {
  const { last } = show(['TEST-a', 'TEST-b', 'TEST-c'], [['test-jdk21'], [], []]);
  press('Move check 1 down');
  expect(last()).toEqual([['TEST-b'], ['TEST-a', 'test-jdk21'], ['TEST-c']]);
  expect(toolsOf(2).getByText('TEST JDK 21')).toBeInTheDocument();
  expect(button('Move check 2 down')).toHaveFocus();
  press('Move check 2 down');
  // The last check cannot go down, so the focus goes to the way back.
  expect(button('Move check 3 down')).toBeDisabled();
  expect(button('Move check 3 up')).toHaveFocus();
  press('Move check 3 up');
  press('Move check 2 up');
  expect(button('Move check 1 down')).toHaveFocus();
});

it('picks a tool, and says why a second JDK cannot be picked', () => {
  const { last } = show(['TEST-a'], [[]]);
  expect(screen.getByText('none: runs in the agent image, as today')).toBeInTheDocument();
  expect(button('Add a tool')).toHaveAttribute('aria-expanded', 'false');
  press('Add a tool');
  expect(button('Add a tool')).toHaveAttribute('aria-expanded', 'true');
  const picker = within(screen.getByRole('group', { name: 'Tools for check 1' }));
  const first = picker.getByRole('button', { name: 'TEST JDK 21' }), second = picker.getByRole('button', { name: 'TEST JDK 25' });
  fireEvent.click(first);
  expect(last()).toEqual([['TEST-a', 'test-jdk21']]);
  expect(first).toHaveAttribute('aria-pressed', 'true');
  expect(first).not.toHaveAttribute('aria-disabled');
  expect(second).toHaveAttribute('aria-disabled', 'true');
  // The title has the full version, and the reason too when the choice is off.
  expect(first).toHaveAccessibleDescription('TEST JDK 21.0.1');
  expect(second).toHaveAccessibleDescription('TEST JDK 25.0.1. This check has TEST JDK 21 already');
  fireEvent.click(second);
  expect(last()).toEqual([['TEST-a', 'test-jdk21']]);
  fireEvent.click(first);
  expect(last()).toEqual([['TEST-a']]);
});

it.each(['Done', 'Escape'])('closes the picker with %s and goes back to its button', way => {
  show(['TEST-a'], [[]]);
  press('Add a tool');
  if (way === 'Done') press('Done');
  else fireEvent.keyDown(button('TEST Node'), { key: 'Escape' });
  expect(screen.queryByRole('group', { name: 'Tools for check 1' })).toBeNull();
  expect(button('Add a tool')).toHaveFocus();
});

it('puts the focus on the next tool after a remove, and at the end on the button that adds one', () => {
  const { last } = show(['TEST-a'], [['test-jdk21', 'test-maven']]);
  press('Remove TEST JDK 21');
  expect(last()).toEqual([['TEST-a', 'test-maven']]);
  expect(button('Remove TEST Maven')).toHaveFocus();
  expect(screen.getByRole('alert')).toHaveTextContent('TEST Maven needs a JDK. Add a JDK to this check.');
  press('Remove TEST Maven');
  expect(button('Add a tool')).toHaveFocus();
  expect(screen.queryByRole('alert')).toBeNull();
});

it('adds a check with its picker open and the focus in its command', () => {
  const { last } = show([], []);
  expect(screen.getByText(/No checks: builds are not verified/)).toBeInTheDocument();
  press('Add a check');
  expect(screen.getByRole('textbox', { name: 'Command 1' })).toHaveFocus();
  expect(screen.getByRole('group', { name: 'Tools for check 1' })).toBeInTheDocument();
  expect(last()).toEqual([['']]);
});

it('goes to the next check after a remove, then to the one before, then to the button that adds one', () => {
  show(['TEST-a', 'TEST-b', 'TEST-c'], [[], [], []]);
  press('Remove check 2');
  expect(screen.getByDisplayValue('TEST-c')).toHaveFocus();
  press('Remove check 2');
  expect(screen.getByDisplayValue('TEST-a')).toHaveFocus();
  press('Remove check 1');
  expect(button('Add a check')).toHaveFocus();
});

it('opens no picker when this version has no tools, and keeps a saved tool in sight until it is removed', () => {
  const { last } = show(['TEST-a', 'TEST-b'], [['test-gone'], []], { offers: [] });
  expect(screen.getByText('This version has no tools to pick.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add a tool' })).toBeNull();
  expect(screen.queryByRole('group', { name: 'Tools of check 2' })).toBeNull();
  expect(screen.getByRole('alert')).toHaveTextContent('This version does not have the tool test-gone.');
  press('Remove test-gone');
  expect(last()).toEqual([['TEST-a'], ['TEST-b']]);
  expect(screen.getByRole('textbox', { name: 'Command 1' })).toHaveFocus();
});

it('says what is wrong with a picked tool that has a security fault', () => {
  show(['TEST-a', 'TEST-b'], [['test-jdk25'], ['test-jdk21']]);
  expect(screen.getAllByText(/TEST fault sentence/)).toHaveLength(1);
  expect(screen.getByText(/TEST fault sentence/)).toHaveTextContent('TEST JDK 25: TEST fault sentence.');
});

it('says what is wrong with a tool before it is picked, and then once', () => {
  show(['TEST-a'], [[]]);
  press('Add a tool');
  expect(within(screen.getByRole('group', { name: 'Tools for check 1' })).getByText(/TEST fault sentence/)).toHaveTextContent('TEST JDK 25: TEST fault sentence.');
  press('TEST JDK 25');
  expect(screen.getAllByText(/TEST fault sentence/)).toHaveLength(1);
});

it('keeps the tools of a check when its command changes', () => {
  const { last } = show(['TEST-a'], [['test-jdk21']]);
  fireEvent.change(screen.getByRole('textbox', { name: 'Command 1' }), { target: { value: 'TEST-b' } });
  expect(last()).toEqual([['TEST-b', 'test-jdk21']]);
});

const pasteInto = (number: number, text: string, start?: number, end = start) => {
  const input = screen.getByRole<HTMLInputElement>('textbox', { name: `Command ${number}` });
  input.setSelectionRange(start ?? input.value.length, end ?? input.value.length);
  // False when the page takes the paste from the browser.
  return fireEvent.paste(input, { clipboardData: { getData: () => text } });
};

const OLD = ['TEST old', 'test-jdk21'];
it.each([
  ['at the start', 0, 0, [['TEST-a'], ['TEST-b'], OLD]],
  ['in the middle', 4, 4, [OLD, ['TEST-a'], ['TEST-b']]],
  ['at the end', 8, 8, [OLD, ['TEST-a'], ['TEST-b']]],
  ['over a part', 4, 8, [['TEST', 'test-jdk21'], ['TEST-a'], ['TEST-b']]],
  ['over all of it', 0, 8, [['TEST-a', 'test-jdk21'], ['TEST-b']]],
] as const)('makes a check of each line that is pasted %s, and joins no two commands', (_, start, end, expected) => {
  const { last } = show(['TEST old', 'TEST-last'], [['test-jdk21'], []]);
  expect(pasteInto(1, '\nTEST-a\r\n\r\n  TEST-b\n', start, end)).toBe(false);
  expect(last()).toEqual([...expected, ['TEST-last']]);
});

it('leaves a paste of one line to the browser', () => {
  show(['TEST-a'], [[]]);
  expect(pasteInto(1, ' TEST-c\n')).toBe(true);
  expect(screen.getAllByRole('textbox')).toHaveLength(1);
});

it.each(['REGISTRY_REQUIRED', 'NO_WORKER'] as const)('says nothing about %s when no check has tools', images => {
  show(['TEST-a'], [[]], { images });
  expect(screen.queryByText(/image registry|run worker/i)).toBeNull();
});

it('links Image registries when one is needed, and only for a check with tools', () => {
  show(['TEST-a'], [['test-node']], { images: 'REGISTRY_REQUIRED' });
  expect(screen.getByRole('alert')).toHaveTextContent('needs an image registry');
  // A new tab, so the form keeps what was typed.
  expect(screen.getByRole('link', { name: 'Open Image registries' })).toHaveAttribute('target', '_blank');
  expect(screen.getByRole('link', { name: 'Open Image registries' })).toHaveAttribute('href', '/settings/image-registries');
  press('Remove TEST Node');
  expect(screen.queryByRole('link')).toBeNull();
});

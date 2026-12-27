import { act, fireEvent, screen, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { reviewPreview } from '../../test/resumeTestData';
import { open } from './resumeDialogFixture';

let wide: boolean;
let changed: Set<() => void>;

beforeEach(() => {
  wide = true;
  changed = new Set();
  vi.spyOn(window, 'matchMedia').mockImplementation(query => ({
    matches: query === '(min-width: 900px)' && wide, media: query, onchange: null,
    addListener: () => {}, removeListener: () => {}, dispatchEvent: () => false,
    addEventListener: (_: string, listener: () => void) => { changed.add(listener); },
    removeEventListener: (_: string, listener: () => void) => { changed.delete(listener); },
  }) as unknown as MediaQueryList);
});

function resize(next: boolean) {
  wide = next;
  act(() => changed.forEach(listener => listener()));
}

it('compares every fact, cost and refusal in a table before anything is selected', async () => {
  const preview = reviewPreview();
  open(1, preview);
  const table = await screen.findByRole('table');
  const rows = within(table).getAllByRole('row');
  preview.choices.forEach((option, column) => {
    expect(within(rows[0]).getAllByRole('columnheader')[column]).toHaveTextContent(option.label);
    option.effects!.forEach((effect, row) =>
      expect(within(rows[row + 1]).getAllByRole('cell')[column]).toHaveTextContent(effect.text));
  });
  expect(within(rows[5]).getAllByRole('cell').map(cell => cell.textContent)).toEqual(['None',
    'None now, at least 4 in total, but only 0 left', 'None now. The total is known after planning and must fit the 0 left.']);
  const dialog = screen.getByRole('dialog');
  expect(dialog).toHaveTextContent('Go back to the plan decision is not available. The remaining build runs cannot cover this option.');
  expect(dialog).toHaveTextContent('Start over is not available. This recovery option is not available for this phase yet.');
  for (const radio of screen.getAllByRole('radio')) expect(radio).not.toBeChecked();
  expect(screen.getByLabelText('Why are you resuming it?')).toBeEnabled();
});

it('keeps the option and the note when the window changes between the two layouts', async () => {
  open();
  fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: 'TEST-kept' } });
  resize(false);
  expect(screen.queryByRole('table')).toBeNull();
  expect(screen.getByRole('radio', { name: 'Continue' })).toBeChecked();
  expect(screen.getByLabelText('Why are you resuming it?')).toHaveValue('TEST-kept');
  expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled();
  resize(true);
  expect(screen.getByRole('table')).toBeInTheDocument();
  expect(screen.getByLabelText('Why are you resuming it?')).toHaveValue('TEST-kept');
});

it('shows the sentence of a server that sends no short facts', async () => {
  const preview = reviewPreview();
  for (const option of preview.choices) delete option.effects;
  delete preview.repairs;
  open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
  expect(screen.queryByRole('table')).toBeNull();
  expect(screen.getByRole('dialog')).toHaveTextContent(preview.choices[0].consequence);
});

it('names the repair a blocked fix would need, and plans nothing for a phase that cannot continue', async () => {
  const preview = reviewPreview();
  preview.phase = 'build';
  Object.assign(preview.choices[0], { available: false, refusals: ['maxRepairsPerItem'], builds: { immediate: 1, minimum: 1, shortfall: true } });
  const { unmount } = open(1, preview);
  expect(await screen.findByRole('table')).toHaveTextContent('1 build that uses 1 repair, but no repair is left');
  unmount();
  preview.phase = 'verify';
  preview.choices[0].builds = { immediate: 0, minimum: null, shortfall: false };
  open(1, preview);
  const row = within(await screen.findByRole('table')).getByRole('row', { name: /Builds needed/ });
  expect(within(row).getAllByRole('cell')[0]).toHaveTextContent(/^Not known$/);
});

it('lets a person read what a blocked option would do in the list', async () => {
  wide = false;
  const preview = reviewPreview();
  open(1, preview);
  const card = (await screen.findByRole('radio', { name: preview.choices[1].label })).closest<HTMLElement>('.resume-card')!;
  expect(within(card).getByRole('radio')).toBeDisabled();
  const facts = within(card).getByText('What it would do').closest('details')!;
  expect(facts).toHaveTextContent('Closed, branch stays');
  expect(card).toHaveTextContent('None now, at least 4 in total, but only 0 left');
});

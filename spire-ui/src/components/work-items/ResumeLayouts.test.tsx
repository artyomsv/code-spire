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
  for (const option of preview.choices)
    for (const effect of option.effects!) expect(table).toHaveTextContent(effect.text);
  expect(within(table).getByRole('row', { name: /Builds needed/ })).toHaveTextContent('At least 4, but only 0 left');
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

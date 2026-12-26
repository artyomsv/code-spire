import { fireEvent, screen, within } from '@testing-library/react';

/** The parts of the open Raise limits panel that its tests read and use. */
export const confirm = () => screen.getByRole('button', { name: 'Raise limits and continue' });
export const builds = () => screen.getByRole('spinbutton', { name: /^More (builds|repairs) for this item only$/ });
export const noteField = () => screen.getByRole('textbox', { name: 'Note' });
export const writeNote = () => fireEvent.change(noteField(), { target: { value: 'TEST-note' } });
export const cells = (limit: RegExp) => within(screen.getByRole('row', { name: limit })).getAllByRole('cell').map(cell => cell.textContent);

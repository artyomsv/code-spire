import { screen } from '@testing-library/react';
import { expect } from 'vitest';

export const PREPARED_NOTE = 'Your approval covers the exact tools. A later app update does not change them for this ticket.';
export const SETUP_NOTE = 'These are the checks of the build setup now.';
export const WRITTEN_NOTE = 'Approval locks in the tools supplied by the app version running when your approval is registered. An app update while this page is open can change which versions you get.';

export function expectNoToolsNote() {
  expect(screen.queryByText(/Your approval covers the exact tools/)).toBeNull();
  expect(screen.queryByText(/Approval locks in the tools/)).toBeNull();
}

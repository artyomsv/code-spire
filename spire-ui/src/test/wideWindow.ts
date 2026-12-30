import { vi } from 'vitest';
import { HAS_ROOM_FOR_DIALOG } from '../components/work-items/NextActionLinks';

/** A desktop: every other media query keeps the answer "no". Restored with the other mocks after each test. */
export function openWideWindow() {
  const narrow = window.matchMedia;
  return vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ ...narrow(query), matches: query === HAS_ROOM_FOR_DIALOG }));
}

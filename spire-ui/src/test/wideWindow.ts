import { act } from '@testing-library/react';
import { vi } from 'vitest';
import { HAS_ROOM_FOR_DIALOG } from '../components/work-items/NextActionLinks';

/** A desktop: every other media query keeps the answer "no". Restored with the other mocks after each test. */
export function openWideWindow() {
  const narrow = window.matchMedia;
  const listeners = new Set<() => void>();
  let isWide = true;
  vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ ...narrow(query), matches: isWide && query === HAS_ROOM_FOR_DIALOG,
    addEventListener: (_: string, listener: () => void) => { listeners.add(listener); },
    removeEventListener: (_: string, listener: () => void) => { listeners.delete(listener); } }) as unknown as MediaQueryList);
  return { makeNarrow: () => act(() => { isWide = false; listeners.forEach(listener => listener()); }) };
}

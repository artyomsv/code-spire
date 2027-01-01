import { useEffect, useRef } from 'react';

interface Return {
  pressed: HTMLElement;
  /** Where the keyboard goes: the first of these that is still on the page. */
  to: ReadonlyArray<HTMLElement | null>;
}

/**
 * Gives the keyboard its place back when work ends. A button that is disabled or removed while it works drops the focus. A
 * person who went somewhere else meanwhile stays there: a test can take 30 seconds.
 *
 * @returns what to call before the work ends, with the button that was pressed
 */
export function useFocusAfterWork(isBusy: boolean) {
  const waiting = useRef<Return | null>(null);
  // After every render: a disabled control takes no focus, so this waits for the first one that is not busy.
  useEffect(() => {
    if (isBusy || !waiting.current) return;
    const { pressed, to } = waiting.current;
    waiting.current = null;
    const focused = document.activeElement;
    if (focused && focused !== document.body && focused !== pressed) return;
    to.find(element => element?.isConnected)?.focus();
  });
  return (pressed: HTMLElement, ...to: Return['to']) => { waiting.current = { pressed, to }; };
}

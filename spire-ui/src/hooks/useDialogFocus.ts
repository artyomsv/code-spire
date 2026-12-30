import { useEffect, type RefObject } from 'react';

const FOCUSABLE = 'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), summary, [tabindex]:not([tabindex="-1"])';

/** What Tab can reach, in order. The contents of a closed fold are not on screen, but its summary is. */
function reachable(dialog: HTMLElement): HTMLElement[] {
  return [...dialog.querySelectorAll<HTMLElement>(FOCUSABLE)].filter(element => {
    const fold = element.closest('details:not([open])');
    return !fold || element.tagName === 'SUMMARY' && element.parentElement === fold && !fold.parentElement?.closest('details:not([open])');
  });
}

/**
 * Keeps the keyboard inside an open dialog and gives the focus back to what opened it. The keys are heard on the
 * document, because a button that is disabled while it has the focus leaves the focus on the page.
 */
export function useDialogFocus(dialog: RefObject<HTMLElement | null>, first: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const opener = document.activeElement;
    first.current?.focus();
    function keepInside(event: KeyboardEvent) {
      const root = dialog.current, focused = document.activeElement;
      if (event.key !== 'Tab' || !root) return;
      // A dialog that opened from this one has the keyboard, and so has another one that this one did not open from.
      if (root.querySelector('[aria-modal="true"]')) return;
      const isInside = root.contains(focused);
      const other = isInside ? null : focused?.closest('[aria-modal="true"]');
      if (other && !other.contains(root)) return;
      const stops = reachable(root);
      const start = stops[0], end = stops[stops.length - 1];
      if (isInside && focused !== (event.shiftKey ? start : end)) return;
      event.preventDefault();
      (event.shiftKey ? end : start)?.focus();
    }
    document.addEventListener('keydown', keepInside);
    return () => {
      document.removeEventListener('keydown', keepInside);
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus();
    };
  }, [dialog, first]);
}

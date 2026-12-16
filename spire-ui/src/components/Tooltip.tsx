import {
  useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactElement, type RefObject,
} from 'react';
import { createPortal } from 'react-dom';

/**
 * Lightweight non-native tooltip. Wraps a single trigger element and shows a
 * themed bubble beside it on hover/focus. The bubble is portalled to <body> and
 * fixed-positioned from the trigger's rect, so it escapes the `overflow: hidden`
 * on cards/tables that would clip a plain CSS `::after` tooltip.
 */
interface Props {
  label: string;
  children: ReactElement;
  /** Extra class on the wrapper (e.g. layout helpers like `tt-push`). */
  className?: string;
}

/** Space between the trigger and the bubble, which the arrow fills. */
const GAP = 8;
/** The least space kept between a bubble and the window's side. */
const EDGE = 12;

/**
 * Keep a bubble centre far enough from both sides that a bubble of the measured width fits; a bubble as wide as the
 * window (CSS caps it at the window less 24 px) is centred. A zero viewport width leaves the centre unchanged.
 */
export function clampToViewport(centre: number, bubbleWidth: number,
                                viewportWidth = typeof window === 'undefined' ? 0 : window.innerWidth): number {
  if (viewportWidth === 0) return centre;
  const half = bubbleWidth / 2 + EDGE;
  if (half * 2 >= viewportWidth) return viewportWidth / 2;
  return Math.min(Math.max(centre, half), viewportWidth - half);
}

/**
 * Whether a bubble of the measured height opens above its trigger: when it does not fit below and fits above, or
 * fits on neither side and above has more room. A zero viewport height keeps it below.
 */
export function opensAbove(trigger: { top: number; bottom: number }, bubbleHeight: number,
                           viewportHeight = typeof window === 'undefined' ? 0 : window.innerHeight): boolean {
  if (viewportHeight === 0) return false;
  const below = viewportHeight - trigger.bottom - GAP;
  const above = trigger.top - GAP;
  if (bubbleHeight <= below) return false;
  return bubbleHeight <= above || above > below;
}

/**
 * The bubble's rendered size: read before the first paint, and again whenever it changes (the same label rewraps when
 * the window narrows), so its side and centre come from its real size.
 */
function useMeasuredSize(ref: RefObject<HTMLSpanElement | null>) {
  const [size, setSize] = useState({ width: 0, height: 0 });
  useLayoutEffect(() => {
    const bubble = ref.current;
    if (!bubble) return undefined;
    const measure = () => setSize(previous => (
      previous.width === bubble.offsetWidth && previous.height === bubble.offsetHeight
        ? previous : { width: bubble.offsetWidth, height: bubble.offsetHeight }));
    measure();
    if (typeof ResizeObserver === 'undefined') return undefined;
    const observer = new ResizeObserver(measure);
    observer.observe(bubble);
    return () => observer.disconnect();
  }, [ref]);
  return size;
}

function TooltipBubble({ label, trigger }: { label: string; trigger: DOMRect }) {
  const ref = useRef<HTMLSpanElement>(null);
  const size = useMeasuredSize(ref);
  const isAbove = opensAbove(trigger, size.height);
  return createPortal(
    <span ref={ref} role="tooltip" className={isAbove ? 'tooltip tooltip-above' : 'tooltip'}
      style={{
        left: clampToViewport(trigger.left + trigger.width / 2, size.width),
        top: isAbove ? trigger.top - GAP : trigger.bottom + GAP,
      }}>
      {label}
    </span>,
    document.body,
  );
}

/** Hover and focus each hold the bubble open; Escape dismisses it until the next hover or focus. */
interface Holders { isHovered: boolean; isFocused: boolean; isDismissed: boolean }

/**
 * While open: follow the trigger through scroll, resize and layout shifts (the page's size changing, as a live
 * refresh does), and dismiss on Escape wherever focus is. A closed tooltip listens to nothing.
 */
function useWhileOpen(isOpen: boolean, update: (change: Partial<Holders>) => void) {
  useEffect(() => {
    if (!isOpen) return undefined;
    const follow = () => update({});
    const dismissOnEscape = (e: globalThis.KeyboardEvent) => {
      if (e.key === 'Escape') update({ isDismissed: true });
    };
    window.addEventListener('scroll', follow, true);
    window.addEventListener('resize', follow);
    document.addEventListener('keydown', dismissOnEscape);
    const layout = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(follow);
    layout?.observe(document.body);
    return () => {
      window.removeEventListener('scroll', follow, true);
      window.removeEventListener('resize', follow);
      document.removeEventListener('keydown', dismissOnEscape);
      layout?.disconnect();
    };
  }, [isOpen, update]);
}

/** The trigger's rect while the bubble is open. */
function useTooltipAnchor() {
  const wrapper = useRef<HTMLSpanElement>(null);
  const holders = useRef<Holders>({ isHovered: false, isFocused: false, isDismissed: false });
  const [trigger, setTrigger] = useState<DOMRect | null>(null);
  const update = useCallback((change: Partial<Holders>) => {
    holders.current = { ...holders.current, ...change };
    const { isHovered, isFocused, isDismissed } = holders.current;
    setTrigger(!isDismissed && (isHovered || isFocused) && wrapper.current
      ? wrapper.current.getBoundingClientRect() : null);
  }, []);
  useWhileOpen(trigger !== null, update);
  return { wrapper, trigger, update };
}

export default function Tooltip({ label, children, className }: Props) {
  const { wrapper, trigger, update } = useTooltipAnchor();
  return (
    <span
      ref={wrapper}
      className={className ? `tt ${className}` : 'tt'}
      onMouseEnter={() => update({ isHovered: true, isDismissed: false })}
      onMouseLeave={() => update({ isHovered: false })}
      onFocusCapture={() => update({ isFocused: true, isDismissed: false })}
      onBlurCapture={() => update({ isFocused: false })}
    >
      {children}
      {trigger && <TooltipBubble label={label} trigger={trigger} />}
    </span>
  );
}

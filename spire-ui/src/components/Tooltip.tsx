import { useCallback, useLayoutEffect, useRef, useState, type ReactElement } from 'react';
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
 * window (CSS caps it at the window less 24 px) is centred. jsdom and SSR (no window) pass the value through.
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
 * fits on neither side and above has more room. jsdom and SSR (no window) keep it below.
 */
export function opensAbove(trigger: { top: number; bottom: number }, bubbleHeight: number,
                           viewportHeight = typeof window === 'undefined' ? 0 : window.innerHeight): boolean {
  if (viewportHeight === 0) return false;
  const below = viewportHeight - trigger.bottom - GAP;
  const above = trigger.top - GAP;
  if (bubbleHeight <= below) return false;
  return bubbleHeight <= above || above > below;
}

/** The bubble, measured before the first paint, so its side and centre come from its real size. */
function TooltipBubble({ label, trigger }: { label: string; trigger: DOMRect }) {
  const ref = useRef<HTMLSpanElement>(null);
  const [size, setSize] = useState({ width: 0, height: 0 });
  useLayoutEffect(() => {
    const bubble = ref.current;
    if (bubble) setSize({ width: bubble.offsetWidth, height: bubble.offsetHeight });
  }, [label]);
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

/** Hover and focus each hold the bubble open: a pointer leaving a focused trigger does not close it. */
export default function Tooltip({ label, children, className }: Props) {
  const [trigger, setTrigger] = useState<DOMRect | null>(null);
  const holders = useRef({ isHovered: false, isFocused: false });
  const update = useCallback((wrapper: HTMLElement, change: Partial<typeof holders.current>) => {
    holders.current = { ...holders.current, ...change };
    const isOpen = holders.current.isHovered || holders.current.isFocused;
    setTrigger(isOpen ? wrapper.getBoundingClientRect() : null);
  }, []);

  return (
    <span
      className={className ? `tt ${className}` : 'tt'}
      onMouseEnter={(e) => update(e.currentTarget, { isHovered: true })}
      onMouseLeave={(e) => update(e.currentTarget, { isHovered: false })}
      onFocusCapture={(e) => update(e.currentTarget, { isFocused: true })}
      onBlurCapture={(e) => update(e.currentTarget, { isFocused: false })}
    >
      {children}
      {trigger && <TooltipBubble label={label} trigger={trigger} />}
    </span>
  );
}

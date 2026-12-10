import {
  useCallback, useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactElement,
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

interface Holders { isHovered: boolean; isFocused: boolean }

/**
 * The trigger's rect while hover or focus holds the bubble open (a pointer leaving a focused trigger does not close
 * it), read again on every scroll and resize so the bubble follows its trigger.
 */
function useTooltipAnchor() {
  const wrapper = useRef<HTMLSpanElement>(null);
  const holders = useRef<Holders>({ isHovered: false, isFocused: false });
  const [trigger, setTrigger] = useState<DOMRect | null>(null);
  const update = useCallback((change: Partial<Holders>) => {
    holders.current = { ...holders.current, ...change };
    const isOpen = holders.current.isHovered || holders.current.isFocused;
    setTrigger(isOpen && wrapper.current ? wrapper.current.getBoundingClientRect() : null);
  }, []);
  const isOpen = trigger !== null;
  useEffect(() => {
    if (!isOpen) return undefined;
    const follow = () => update({});
    window.addEventListener('scroll', follow, true);
    window.addEventListener('resize', follow);
    return () => {
      window.removeEventListener('scroll', follow, true);
      window.removeEventListener('resize', follow);
    };
  }, [isOpen, update]);
  return { wrapper, trigger, update };
}

/** Escape hides an open bubble that covers something; the next hover or focus opens it again. */
export default function Tooltip({ label, children, className }: Props) {
  const { wrapper, trigger, update } = useTooltipAnchor();
  const hideOnEscape = (e: KeyboardEvent) => {
    if (e.key === 'Escape') update({ isHovered: false, isFocused: false });
  };

  return (
    <span
      ref={wrapper}
      className={className ? `tt ${className}` : 'tt'}
      onMouseEnter={() => update({ isHovered: true })}
      onMouseLeave={() => update({ isHovered: false })}
      onFocusCapture={() => update({ isFocused: true })}
      onBlurCapture={() => update({ isFocused: false })}
      onKeyDown={hideOnEscape}
    >
      {children}
      {trigger && <TooltipBubble label={label} trigger={trigger} />}
    </span>
  );
}

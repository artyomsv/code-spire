import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import Tooltip, { clampToViewport, opensAbove } from './Tooltip';

const realHeight = window.innerHeight;
afterEach(() => { Object.defineProperty(window, 'innerHeight', { configurable: true, value: realHeight }); });

describe('opensAbove', () => {
  it('opens above a trigger whose bubble does not fit below but fits above', () => {
    expect(opensAbove({ top: 780, bottom: 796 }, 40, 800)).toBe(true);
  });

  it('opens below when the bubble fits there', () => {
    expect(opensAbove({ top: 100, bottom: 116 }, 40, 800)).toBe(false);
  });

  // The review's case (PR #530): six wrapped lines, 75 px below the trigger and hundreds above.
  it('measures the bubble: a tall one opens above although a short one would fit below', () => {
    expect(opensAbove({ top: 709, bottom: 725 }, 60, 800)).toBe(false);
    expect(opensAbove({ top: 709, bottom: 725 }, 110, 800)).toBe(true);
  });

  it('picks the side with more room when it fits on neither', () => {
    expect(opensAbove({ top: 70, bottom: 92 }, 80, 120)).toBe(true);
    expect(opensAbove({ top: 40, bottom: 62 }, 80, 120)).toBe(false);
  });

  it('stays below with no window to measure', () => {
    expect(opensAbove({ top: 780, bottom: 796 }, 40, 0)).toBe(false);
  });
});

describe('clampToViewport', () => {
  it('keeps a bubble of the measured width inside both edges', () => {
    expect(clampToViewport(10, 340, 1200)).toBe(182);
    expect(clampToViewport(1190, 340, 1200)).toBe(1018);
    expect(clampToViewport(600, 340, 1200)).toBe(600);
  });

  it('centres a bubble as wide as a narrow window', () => {
    expect(clampToViewport(40, 296, 320)).toBe(160);
  });

  it('preserves the centre when no viewport is available', () => {
    expect(clampToViewport(40, 296, 0)).toBe(40);
  });
});

/** A trigger rect at `top`, 16 px tall. */
const rectAt = (top: number): DOMRect =>
  ({ top, bottom: top + 16, left: 100, right: 120, width: 20, height: 16, x: 100, y: top, toJSON: () => ({}) });

describe('Tooltip', () => {
  function showTriggerAt(top: number) {
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 800 });
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(rectAt(top));
    render(<Tooltip label="TEST-label"><button type="button">TEST-trigger</button></Tooltip>);
    return screen.getByRole('button', { name: 'TEST-trigger' });
  }
  const showNearTheBottom = () => showTriggerAt(780);

  // 67 px stay below a trigger ending at 725 px: the measured height alone decides the side.
  it('opens a short bubble below and a tall one above the same trigger', () => {
    const height = vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockReturnValue(20);
    const trigger = showTriggerAt(709);
    act(() => trigger.focus());
    expect(screen.getByRole('tooltip').style.top).toBe('733px');
    act(() => trigger.blur());
    height.mockReturnValue(110);
    act(() => trigger.focus());
    expect(screen.getByRole('tooltip')).toHaveClass('tooltip-above');
    expect(screen.getByRole('tooltip').style.top).toBe('701px');
  });

  it('follows its trigger when the page scrolls', () => {
    const trigger = showTriggerAt(300);
    act(() => trigger.focus());
    expect(screen.getByRole('tooltip').style.top).toBe('324px');
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(rectAt(200));
    act(() => { window.dispatchEvent(new Event('scroll')); });
    expect(screen.getByRole('tooltip').style.top).toBe('224px');
  });

  it('centres a measured bubble so it stays inside the window', () => {
    vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockReturnValue(340);
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(
      { ...rectAt(300), left: 30, right: 50, x: 30 });
    render(<Tooltip label="TEST-label"><button type="button">TEST-trigger</button></Tooltip>);
    const trigger = screen.getByRole('button', { name: 'TEST-trigger' });
    act(() => trigger.focus());
    // Centred at 40 px, half of 340 px plus the 12 px edge pushes it to 182 px.
    expect(screen.getByRole('tooltip').style.left).toBe('182px');
  });

  it('listens to the page only while open', () => {
    const add = vi.spyOn(window, 'addEventListener');
    const remove = vi.spyOn(window, 'removeEventListener');
    const trigger = showTriggerAt(300);
    expect(add.mock.calls.some(([type]) => type === 'scroll')).toBe(false);
    act(() => trigger.focus());
    expect(add.mock.calls.some(([type]) => type === 'scroll')).toBe(true);
    act(() => trigger.blur());
    expect(remove.mock.calls.some(([type]) => type === 'scroll')).toBe(true);
  });

  it('dismisses only on Escape, also when focus is elsewhere', () => {
    const trigger = showTriggerAt(300);
    fireEvent.mouseEnter(trigger);
    fireEvent.keyDown(document.body, { key: 'Shift' });
    expect(screen.getByRole('tooltip')).toBeInTheDocument();
    fireEvent.keyDown(document.body, { key: 'Escape' });
    expect(screen.queryByRole('tooltip')).toBeNull();
  });

  it('keeps a bubble reopened by the pointer while the dismissed trigger still has focus', () => {
    const trigger = showTriggerAt(300);
    act(() => trigger.focus());
    fireEvent.keyDown(trigger, { key: 'Escape' });
    fireEvent.mouseEnter(trigger);
    fireEvent.mouseLeave(trigger);
    expect(screen.getByRole('tooltip')).toBeInTheDocument();
  });

  it('hides on Escape while the trigger keeps focus, and opens again on the next focus', () => {
    const trigger = showTriggerAt(300);
    act(() => trigger.focus());
    fireEvent.keyDown(trigger, { key: 'Escape' });
    expect(screen.queryByRole('tooltip')).toBeNull();
    expect(document.activeElement).toBe(trigger);
    act(() => trigger.blur());
    act(() => trigger.focus());
    expect(screen.getByRole('tooltip')).toBeInTheDocument();
  });

  it('places the bubble above a trigger at the bottom of the window, its bottom edge at the gap', () => {
    // Render first: inside act() the render is not committed until act returns, so the trigger would not exist yet.
    const trigger = showNearTheBottom();
    act(() => trigger.focus());
    const bubble = screen.getByRole('tooltip');
    expect(bubble).toHaveClass('tooltip-above');
    expect(bubble.style.top).toBe('772px');
  });

  it('stays open while focused after the pointer leaves, and closes on blur', () => {
    const trigger = showNearTheBottom();
    act(() => trigger.focus());
    fireEvent.mouseEnter(trigger);
    fireEvent.mouseLeave(trigger);
    expect(screen.getByRole('tooltip')).toHaveTextContent('TEST-label');
    act(() => trigger.blur());
    expect(screen.queryByRole('tooltip')).toBeNull();
  });
});

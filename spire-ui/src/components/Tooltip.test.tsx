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
});

describe('Tooltip', () => {
  function showNearTheBottom() {
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 800 });
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(
      { top: 780, bottom: 796, left: 100, right: 120, width: 20, height: 16, x: 100, y: 780, toJSON: () => ({}) });
    render(<Tooltip label="TEST-label"><button type="button">TEST-trigger</button></Tooltip>);
    return screen.getByRole('button', { name: 'TEST-trigger' });
  }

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

import type { UsageSeatReport } from './usageApi';

// A seat's vendor limits, read from the named numbers its last response carried (x-codex-<window>-…). The names are
// recalled from codex-cli, not measured (docs/UNVERIFIED.md, "Seat limit detection"), so a name this does not know is
// listed raw rather than dropped.

export const WINDOWS = ['primary', 'secondary'] as const;

export interface SeatWindow {
  name: (typeof WINDOWS)[number];
  /** "5 h window" when the vendor said how long the window is, else "Primary window". */
  label: string;
  usedPercent: number;
  resetsAt: Date | null;
}

const key = (w: string, part: string) => `x-codex-${w}-${part}`;

/** The names a window's numbers use, so the rest can be listed raw. */
const windowKeys = (w: string): string[] =>
  ['used-percent', 'reset-after-seconds', 'reset-at', 'window-minutes'].map(part => key(w, part));

const WEEK_MINUTES = 60 * 24 * 7;

function windowLabel(w: string, minutes: number | undefined): string {
  if (minutes === undefined || minutes === 0) return `${w[0].toUpperCase()}${w.slice(1)} window`;
  if (minutes === WEEK_MINUTES) return 'Weekly window';
  if (minutes % (60 * 24) === 0) return `${minutes / (60 * 24)} d window`;
  if (minutes % 60 === 0) return `${minutes / 60} h window`;
  return `${minutes} min window`;
}

function resetOf(w: string, report: UsageSeatReport): Date | null {
  const after = report.numbers[key(w, 'reset-after-seconds')];
  if (after !== undefined) return new Date(new Date(report.observedAt).getTime() + after * 1000);
  const absolute = report.numbers[key(w, 'reset-at')];
  return absolute === undefined ? null : new Date(absolute * 1000);
}

/**
 * Each window whose percentage the vendor reported; a window without one is not shown at all. Nor is one of
 * 0 minutes with nothing used: Codex sent the second set as zeroes (measured 2026-12-14, docs/UNVERIFIED.md). One with
 * a use is shown whatever its length, so a reached limit is never hidden.
 */
export function seatWindows(report: UsageSeatReport | null): SeatWindow[] {
  if (!report) return [];
  return WINDOWS.flatMap(w => {
    const usedPercent = report.numbers[key(w, 'used-percent')];
    const minutes = report.numbers[key(w, 'window-minutes')];
    if (usedPercent === undefined || (minutes === 0 && usedPercent === 0)) return [];
    return [{ name: w, label: windowLabel(w, minutes), usedPercent, resetsAt: resetOf(w, report) }];
  });
}

/** The window started again since the report, so its percentage is about a window that is over. */
export function isResetPassed(limit: SeatWindow, now: Date = new Date()): boolean {
  return limit.resetsAt !== null && limit.resetsAt <= now;
}

/** "name: value" for every reported number that no shown window explains. */
export function otherNumbers(report: UsageSeatReport | null): string[] {
  if (!report) return [];
  const shown = new Set(seatWindows(report).flatMap(win => windowKeys(win.name)));
  return Object.keys(report.numbers).filter(name => !shown.has(name)).map(name => `${name}: ${report.numbers[name]}`);
}

/** "in 2 h 05 m", "in 3 d", "now" for a reset already passed. */
export function resetsIn(at: Date, now: Date = new Date()): string {
  const minutes = Math.round((at.getTime() - now.getTime()) / 60_000);
  if (minutes <= 0) return 'now';
  if (minutes >= 60 * 48) return `in ${Math.round(minutes / (60 * 24))} d`;
  if (minutes >= 60) return `in ${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, '0')} m`;
  return `in ${minutes} m`;
}

/** A window's reset in words. Beside "reset passed" no percentage is shown (`isResetPassed`). */
export function resetText(limit: SeatWindow): string {
  if (limit.resetsAt === null) return 'reset not reported';
  return isResetPassed(limit) ? 'reset passed' : `resets ${resetsIn(limit.resetsAt)}`;
}

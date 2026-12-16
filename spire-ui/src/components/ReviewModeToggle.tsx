import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { getReviewMode, reviewModeKey, setReviewMode, type ReviewMode } from '../api';
import { writeLive } from '../liveCache';

/** Coerce any value to a valid mode; anything but 'observe' is 'active' (matches the backend). */
export function normalizeMode(value: unknown): ReviewMode {
  return String(value).trim().toLowerCase() === 'observe' ? 'observe' : 'active';
}

const MODE_INFO =
  'Active runs the full pipeline and posts comments to PRs. ' +
  'Observe registers PRs on the dashboard but posts nothing — no diff fetch, no LLM call, no comments. ' +
  'Every /command in a PR is refused and replies go unanswered. ' +
  'Your own Re-run button still works — that is the operator override. ' +
  'Takes effect on the next PR event, command or reply; no restart.';

/**
 * Global observe/active switch, docked at the bottom of the sidebar. Reads the
 * current mode on mount and flips it live (PUT /api/settings/review-mode) — the
 * orchestrator picks the new mode up on the next PR event, no restart. Optimistic
 * with revert-on-error.
 */
export default function ReviewModeToggle() {
  const client = useQueryClient();
  const read = useQuery({ queryKey: reviewModeKey, queryFn: async () => normalizeMode((await getReviewMode()).mode) });
  const mode: ReviewMode | null = read.data ?? null;
  const setMode = (next: ReviewMode | null) => { if (next) writeLive(client, reviewModeKey, next); };
  const [busy, setBusy] = useState(false);
  const [actionError, setError] = useState<string | null>(null);
  const error = actionError ?? (read.error ? (read.error instanceof Error ? read.error.message : String(read.error)) : null);

  async function toggle(next: ReviewMode) {
    if (busy || next === mode) return;
    const prev = mode;
    setBusy(true);
    setError(null);
    setMode(next); // optimistic
    try {
      const r = await setReviewMode(next);
      setMode(normalizeMode(r.mode));
    } catch (err) {
      setMode(prev); // revert
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }

  const active = mode === 'active';

  return (
    <div className="rail-mode">
      <div className="rail-mode-top">
        <span className="rail-mode-title">Review mode</span>
        <span className="info" tabIndex={0} role="note" aria-label={MODE_INFO}>
          <svg viewBox="0 0 16 16" width="13" height="13" fill="none" aria-hidden="true">
            <circle cx="8" cy="8" r="6.3" stroke="currentColor" strokeWidth="1.3" />
            <path d="M8 7.2v3.4M8 5.1v0.01" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
          </svg>
          <span className="info-pop" role="tooltip">{MODE_INFO}</span>
        </span>
      </div>
      <div className="rail-mode-row">
        <label className="switch">
          <input
            type="checkbox"
            role="switch"
            aria-label="Active reviewing"
            checked={active}
            disabled={busy || mode === null}
            onChange={(e) => toggle(e.target.checked ? 'active' : 'observe')}
          />
          <span className="switch-track">
            <span className="switch-thumb"></span>
          </span>
        </label>
        <span className={`rail-mode-state ${mode === null ? '' : active ? 'on' : 'off'}`}>
          {mode === null ? 'Loading…' : active ? 'Active' : 'Observe'}
        </span>
      </div>
      {error && <div className="rail-mode-err">{error}</div>}
    </div>
  );
}

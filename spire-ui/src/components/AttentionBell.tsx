import { useState } from 'react';
import { Link } from 'react-router';
import { Bell, CircleAlert, TriangleAlert } from 'lucide-react';
import { useAttention } from '../hooks/useAttention';
import { useClockTick } from '../hooks/useClockTick';
import { dismissAttention } from '../api';
import { formatEventTime } from '../format';
import { ago } from '../render';
import Tooltip from './Tooltip';

/**
 * Where a row's link goes, as its visible text. Every row used to read "Settings", which told the
 * operator nothing about where they were about to land and left several rows' links
 * indistinguishable from each other — including to a screen reader, which announces link text.
 */
const ACTION_LABELS: Record<string, string> = {
  '/settings/repositories': 'Settings · Repositories',
  '/settings/accounts': 'Settings · Accounts',
  // The two addresses these screens had until 2026-09-07. A row emitted by a not-yet-upgraded
  // service still carries them; it must read as the screen it lands on, not as "Open".
  '/settings/webhooks': 'Settings · Repositories',
  '/settings/providers': 'Settings · Accounts',
  '/settings/ai-providers': 'Settings · AI providers',
  // The address the model settings had before AI providers; it redirects there.
  '/settings/llm': 'Settings · AI providers',
  '/settings/context': 'Settings · Context',
  '/settings/dlq': 'Dead-letter',
  '/': 'Reviews',
};

/**
 * Keyed on the path alone: a row that names one record deep-links to it with `?edit=<id>`, and
 * matching the whole string would miss the map and label every such row "Open".
 */
function actionLabel(action: string): string {
  return ACTION_LABELS[action.split('?')[0]] ?? 'Open';
}

/**
 * Conditions needing the operator's attention, pushed by each service as they change.
 *
 * <p>Almost every row is a derived condition with no dismiss: fixing the cause is what removes it,
 * and offering to silence something repairable would let a broken system look healthy. The exception
 * is a stuck or failed review — a past event no repair can clear — which is why only those rows carry
 * a `dismiss` and the server decides which ones do.
 *
 * <p>Zero conditions renders NO badge rather than a green tick. The panel only knows about the
 * conditions it checks, so "all clear" is a claim it cannot make.
 */
export default function AttentionBell() {
  const { items } = useAttention();
  const [open, setOpen] = useState(false);
  // The feeds push only when the condition list changes, so on an idle dashboard nothing else re-renders a row's age.
  useClockTick(open);

  /**
   * No local removal and no refetch: acknowledging is a server-side state change, and the server
   * pushes the new condition list down the socket. What the operator sees is therefore always what
   * the server believes, and a failed dismiss leaves the row visible -- the honest outcome.
   */
  const dismiss = (path: string) => {
    void dismissAttention(path);
  };

  const blocking = items.some((item) => item.severity === 'BLOCKING');
  const tone = blocking ? 'blocking' : 'warning';
  // The accessible name must carry the same information the badge carries visually — the count,
  // not just the fact — so a screen-reader user isn't told the opposite of what's on screen.
  const attentionLabel =
    items.length === 0
      ? 'Nothing needs attention'
      : items.length === 1
        ? '1 condition needs attention'
        : `${items.length} conditions need attention`;

  return (
    <div className="attention">
      <Tooltip label={items.length === 0 ? 'Nothing needs attention' : 'Needs attention'}>
        <button
          className="iconbtn"
          data-testid="attention-toggle"
          aria-label={attentionLabel}
          aria-expanded={open}
          onClick={() => setOpen(!open)}
        >
          <Bell size={17} />
          {items.length > 0 && (
            <span className={`attention-count ${tone}`} data-testid="attention-count">
              {items.length}
            </span>
          )}
        </button>
      </Tooltip>

      {open && (
        <div className="attention-panel" role="dialog" aria-label="Needs attention">
          {items.length === 0 ? (
            <p className="attention-empty">No conditions need attention.</p>
          ) : (
            <ul className="attention-list">
              {items.map((item) => (
                <li key={`${item.code}:${item.subject ?? ''}:${item.action ?? ''}`} className={`attention-row ${item.severity.toLowerCase()}`}>
                  <span className="attention-icon">
                    {item.severity === 'BLOCKING' ? <CircleAlert size={15} /> : <TriangleAlert size={15} />}
                  </span>
                  <span className="attention-body">
                    {item.subject && <span className="attention-subject">{item.subject}</span>}
                    <span className="attention-message">{item.message}</span>
                    <span className="attention-row-actions">
                      {item.since && (
                        <span className="attention-since" title={formatEventTime(item.since)}>
                          {ago(item.since)}
                        </span>
                      )}
                      {item.action && (
                        <Link className="attention-action" to={item.action} onClick={() => setOpen(false)}>
                          {actionLabel(item.action)}
                        </Link>
                      )}
                      {item.dismiss && (
                        <button
                          type="button"
                          className="attention-dismiss"
                          aria-label={`Dismiss: ${item.subject ?? item.code}`}
                          onClick={() => void dismiss(item.dismiss as string)}
                        >
                          Dismiss
                        </button>
                      )}
                    </span>
                  </span>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}

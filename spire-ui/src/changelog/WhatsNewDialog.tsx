import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { useQuery } from '@tanstack/react-query';
import { Link, useLocation } from 'react-router';
import { X } from 'lucide-react';
import { markChangelogSeen } from '../api';
import type { Me } from '../session';
import { changelogReleasesKey } from './ChangelogPage';
import { decideWhatsNew, groupEntries, loadReleases, type WhatsNewDecision } from './whatsNew';

const MAX_LINES = 8;

interface WhatsNewDialogProps {
  me: Me | null;
}

type Shown = Extract<WhatsNewDecision, { kind: 'show' }>;

/**
 * What changed since the release this operator last saw, shown once after an upgrade.
 *
 * <p>The decision is taken once per page load, when the session and the bundled releases are both
 * known. Every way to close it (Got it, Esc, the close icon, All changes) records the newest release
 * as seen; a click on the overlay does not close it, so a stray click cannot spend the one showing.
 *
 * <p>It is drawn on the body: its parent, the top bar, has a backdrop-filter, and a fixed overlay inside
 * such an element is placed against that element instead of the window.
 */
export default function WhatsNewDialog({ me }: WhatsNewDialogProps) {
  const location = useLocation();
  const { data: releases } = useQuery({ queryKey: changelogReleasesKey, queryFn: loadReleases, staleTime: Infinity });
  const [shown, setShown] = useState<Shown | null>(null);
  const decided = useRef(false);

  useEffect(() => {
    if (decided.current || !me || !releases) return;
    decided.current = true;
    // No marker (an older backend) or an unreadable one (null): show nothing and write nothing. Treating
    // either as empty would overwrite the real marker and hide the releases this operator missed.
    if (me.changelogSeenVersion == null) return;
    const decision = decideWhatsNew({
      signedIn: me.authEnabled && me.authenticated,
      path: location.pathname,
      seen: me.changelogSeenVersion,
      releases,
    });
    if (decision.kind === 'mark') void markChangelogSeen(decision.version);
    if (decision.kind === 'show') setShown(decision);
  }, [me, releases, location.pathname]);

  if (!shown) return null;
  const close = () => {
    setShown(null);
    void markChangelogSeen(shown.version);
  };
  return createPortal(<WhatsNewContent shown={shown} onClose={close} />, document.body);
}

function WhatsNewContent({ shown, onClose }: { shown: Shown; onClose: () => void }) {
  const dialog = useRef<HTMLDivElement>(null);
  const gotIt = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const before = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    gotIt.current?.focus();
    return () => before?.focus();
  }, []);

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      onClose();
    }
    if (event.key === 'Tab') keepFocusInside(event, dialog.current);
  };

  const count = shown.releases.length;
  return (
    <div className="modal-overlay">
      <div className="modal whats-new" ref={dialog} role="dialog" aria-modal="true" aria-labelledby="whats-new-title" onKeyDown={onKeyDown}>
        <div className="modal-head">
          <h3 id="whats-new-title">What's new</h3>
          <button type="button" className="iconbtn" aria-label="Close" onClick={onClose}>
            <X size={16} />
          </button>
        </div>
        <div className="modal-body">
          <p className="whats-new-range mono">{shown.from} → {shown.version} · {count} {count === 1 ? 'release' : 'releases'}</p>
          {groupEntries(shown.releases).map((group) => (
            <section key={group.label} className="changelog-group">
              <h4>{group.label}</h4>
              <ul>
                {group.headlines.slice(0, MAX_LINES).map((headline) => <li key={headline}>{headline}</li>)}
                {group.headlines.length > MAX_LINES && <li className="whats-new-more">and {group.headlines.length - MAX_LINES} more</li>}
              </ul>
            </section>
          ))}
          <div className="modal-actions">
            <Link className="btn-ghost" to="/changelog" onClick={onClose}>All changes</Link>
            <button type="button" className="btn" ref={gotIt} onClick={onClose}>Got it</button>
          </div>
        </div>
      </div>
    </div>
  );
}

/** Tab and Shift+Tab cycle inside the dialog instead of leaving it for the page behind. */
function keepFocusInside(event: KeyboardEvent<HTMLDivElement>, root: HTMLElement | null) {
  if (!root) return;
  const focusable = Array.from(root.querySelectorAll<HTMLElement>('a[href], button:not([disabled])'));
  if (focusable.length === 0) return;
  const first = focusable[0];
  const last = focusable[focusable.length - 1];
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault();
    last.focus();
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault();
    first.focus();
  }
}

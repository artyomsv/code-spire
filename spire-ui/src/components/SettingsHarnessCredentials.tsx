import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { KeyRound } from 'lucide-react';
import {
  clearHarnessCredentialRejection, deleteHarnessCredential, disableHarnessCredential,
  enableHarnessCredential, fetchHarnessCredentials, harnessCredentialsKey, restHarnessCredential,
  type HarnessCredentialView,
} from '../api';
import { usageKey } from '../usageApi';
import { invalidateLive } from '../liveCache';
import { memberState } from './harnessCredentialState';
import HarnessSubscriptionSignIn from './HarnessSubscriptionSignIn';
import SidePanel from './SidePanel';

/** The harness a subscription can pay for. One arm has one today, and the screen says so rather than
 * offering a choice with a single entry in it. */
const SUBSCRIPTION_HARNESS = 'codex';

const when = (value: string | null) => (value ? new Date(value).toLocaleString() : '—');

/** Server refusals that have a sentence; anything else is shown as the server said it. */
function sentence(message: string): string {
  if (message.includes('subscription_account_taken'))
    return 'Another seat is already signed in to this account. Switch that one off first.';
  if (message.includes('harness_credential_still_on')) return 'Switch it off before deleting it.';
  return message;
}

/**
 * The subscription seats of the harness credential pool (FR-F12, ADR-031), on the Harnesses tab of AI providers. The
 * pool's API keys are on the provider cards. No response carries a sign-in: the API has no field for one.
 */
export default function SettingsHarnessCredentials() {
  const client = useQueryClient();
  const read = useQuery({ queryKey: harnessCredentialsKey, queryFn: () => fetchHarnessCredentials() });
  const members: HarnessCredentialView[] | null = read.data?.filter(member => member.authMode === 'SUBSCRIPTION') ?? null;
  const [actionError, setError] = useState(''), [notice, setNotice] = useState('');
  const error = actionError || (read.error ? String(read.error instanceof Error ? read.error.message : read.error) : '');
  const [busy, setBusy] = useState(false);
  const [signingIn, setSigningIn] = useState(false);
  // The member an operator asked to delete, waiting for them to confirm.
  const [deleting, setDeleting] = useState<string | null>(null);

  const reload = (message: string) => { setNotice(message); void invalidateLive(client, harnessCredentialsKey); void invalidateLive(client, usageKey); };

  async function act(action: () => Promise<unknown>, message: string) {
    setBusy(true); setError('');
    try { await action(); reload(message); }
    catch (failure) { setError(sentence(String(failure instanceof Error ? failure.message : failure))); }
    finally { setBusy(false); setDeleting(null); }
  }

  // Its own path rather than act(): the message depends on what the server did.
  async function remove(member: HarnessCredentialView) {
    setBusy(true); setError('');
    try {
      const outcome = await deleteHarnessCredential(member.id);
      reload(outcome === 'ERASED'
        ? `${member.label} is deleted. Runs that used it still show its name; its secret is erased.`
        : `${member.label} is deleted.`);
    } catch (failure) { setError(sentence(String(failure instanceof Error ? failure.message : failure))); }
    finally { setBusy(false); setDeleting(null); }
  }

  return (
    <div className="card">
      <div className="prov-head">
        <h2 className="prov-title"><KeyRound size={15} className="an-title-icon" /> Subscription seats</h2>
        <div className="prov-actions">
          <button className="btn" type="button" disabled={busy || signingIn}
            onClick={() => { setNotice(''); setSigningIn(true); }}>
            Sign in with a Codex subscription
          </button>
        </div>
      </div>

      <p className="prov-note">
        A signed-in Codex subscription pays for builds whose setup says Pay with: subscription. Builds share
        it, within the subscription's own limits. A build on it costs nothing per token; its token counts
        are still recorded.
      </p>

      {signingIn && (
        <SidePanel title="Sign in with a Codex subscription" busy={false} onClose={() => setSigningIn(false)}
          actions={<button className="btn-ghost" type="button" onClick={() => setSigningIn(false)}>Close</button>}>
          <HarnessSubscriptionSignIn harness={SUBSCRIPTION_HARNESS} done={label => {
            setSigningIn(false);
            // Says what actually happened. "Runs can now be paid by the subscription" was false:
            // nothing selects, injects or bills one yet, and the credential is deliberately
            // unreachable by every run until all three exist.
            reload(`Saved ${label}. Builds whose setup pays with a subscription can use it now.`);
          }} />
        </SidePanel>
      )}

      {notice && <p className="prov-note" role="status">{notice}</p>}
      {error && <p className="prov-error" role="alert">{error}</p>}

      {members !== null && members.length === 0 && (
        <div className="wh-empty" role="status">
          <div className="wh-empty-icon"><KeyRound size={20} /></div>
          <p className="an-empty-title">No seat yet</p>
          <p className="prov-note">Until one is signed in, reviews and builds are paid with an API key only.</p>
        </div>
      )}

      {members !== null && members.length > 0 && (
        <table className="prov-table">
          <thead>
            <tr>
              <th>Label</th><th>Harness</th><th>State</th><th>Last used</th><th className="cell-r">Actions</th>
            </tr>
          </thead>
          <tbody>
            {members.map(member => {
              const shown = memberState(member);
              return (
                <tr key={member.id}>
                  <td>{member.label}</td>
                  <td>{member.type}</td>
                  <td>
                    <span className={shown.tone}>{shown.label}</span>
                    {member.rateLimitedUntil && <span className="prov-sub"> until {when(member.rateLimitedUntil)}</span>}
                    {member.rejectedAt && <span className="prov-sub"> at {when(member.rejectedAt)}</span>}
                  </td>
                  <td>{when(member.lastUsedAt)}</td>
                  <td className="cell-r">
                    {member.rejectedAt && (
                      <button className="btn-ghost sm" type="button" disabled={busy}
                        onClick={() => void act(() => clearHarnessCredentialRejection(member.id),
                          `${member.label} may be tried again. Sign in again if the vendor revoked it.`)}>
                        Try again
                      </button>
                    )}
                    {member.rateLimitedUntil && !member.rejectedAt && (
                      <button className="btn-ghost sm" type="button" disabled={busy}
                        onClick={() => void act(() => restHarnessCredential(member.id), `${member.label} is resting.`)}>
                        Rest longer
                      </button>
                    )}
                    {member.enabled ? (
                      <button className="btn-ghost sm danger" type="button" disabled={busy}
                        onClick={() => void act(() => disableHarnessCredential(member.id), `${member.label} is switched off.`)}>
                        Switch off
                      </button>
                    ) : (
                      <>
                      <button className="btn-ghost sm" type="button" disabled={busy}
                        onClick={() => void act(() => enableHarnessCredential(member.id), `${member.label} is back in the pool.`)}>
                        Switch on
                      </button>
                      {deleting !== member.id && <button className="btn-ghost sm danger" type="button" disabled={busy}
                        onClick={() => setDeleting(member.id)}>Delete</button>}
                      {deleting === member.id && <>
                        <span className="prov-sub"> Its stored sign-in is erased for good. </span>
                        <button className="btn-ghost sm danger" type="button" disabled={busy}
                          onClick={() => void remove(member)}>Delete it</button>
                        <button className="btn-ghost sm" type="button" disabled={busy} onClick={() => setDeleting(null)}>Keep</button>
                      </>}
                      </>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}

      {members === null && !error && <p className="prov-note" role="status" aria-busy="true">Loading the seats…</p>}
    </div>
  );
}

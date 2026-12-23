import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  generalSettingsKey,
  getCapSettings,
  getConversationSettings,
  getReviewSettings,
} from '../api';
import { usageKey } from '../usageApi';
import { invalidateLive } from '../liveCache';
import { getReviewDiffLimit } from '../reviewDiffLimitApi';
import { getReviewMaxAgents } from '../reviewMaxAgentsApi';
import { getAutomaticRestart } from '../automaticRestartApi';
import { getCheckLogLimit } from '../checkLogLimitApi';
import BuildStoreCard from './BuildStoreCard';
import CapFields, { initialCapFields } from './CapSettings';
import ConversationFields from './ConversationSettings';
import ReviewFields from './ReviewSettings';
import ReviewDiffLimitField from './ReviewDiffLimitField';
import ReviewMaxAgentsField from './ReviewMaxAgentsField';
import AutomaticRestartFields from './AutomaticRestartFields';
import CheckLogLimitField from './CheckLogLimitField';
import {
  checkLogFields,
  diffLimitFields,
  maxAgentsFields,
  restartFields,
  saveChangedGroups,
  validateGeneral,
  type GeneralForm,
} from './generalSettingsForm';

/**
 * General preferences. The page owns the state and the single Save for BOTH groups — they are two
 * endpoints, but that is an implementation detail an operator should not have to notice as two buttons.
 * Only the group that actually changed is written.
 *
 * The groups stay visually separate (plain headings, not nested panels) because their retry budgets
 * differ: a review that exhausts its attempts is reported as failed, while a follow-up answer is
 * dead-lettered for replay.
 */
export default function SettingsGeneral() {
  const client = useQueryClient();
  // Every editable field, as one form: the limits are kept as text, so a blank field sends null, never 0.
  const [form, setForm] = useState<GeneralForm | null>(null);
  const [loaded, setLoaded] = useState<GeneralForm | null>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const read = useQuery({
    queryKey: generalSettingsKey,
    queryFn: async () => {
      const [review, conversation, caps, diffLimit, maxAgents, restart, checkLog] = await Promise.all([
        getReviewSettings(),
        getConversationSettings(),
        getCapSettings(),
        getReviewDiffLimit(),
        getReviewMaxAgents(),
        getAutomaticRestart(),
        getCheckLogLimit(),
      ]);
      return { review, conversation, caps, diffLimit, maxAgents, restart, checkLog };
    },
  });
  // The form fills once, from a read made on this visit: a cached copy may be out of date, and a save would send it
  // back (PR 357, M-1). A later re-read (a reconnect) never overwrites what the operator is typing.
  const filled = useRef(false);
  const fresh = read.isFetchedAfterMount && read.isSuccess ? read.data : undefined;
  useEffect(() => {
    if (!fresh || filled.current) return;
    filled.current = true;
    const stored: GeneralForm = {
      review: fresh.review,
      conversation: fresh.conversation,
      caps: initialCapFields(fresh.caps),
      ...diffLimitFields(fresh.diffLimit),
      ...maxAgentsFields(fresh.maxAgents),
      ...restartFields(fresh.restart),
      ...checkLogFields(fresh.checkLog),
    };
    setForm(stored);
    setLoaded(stored);
  }, [fresh]);
  const readError = read.error ? (read.error instanceof Error ? read.error.message : String(read.error)) : null;

  function showStored(stored: GeneralForm) {
    setForm(stored);
    setLoaded(stored);
  }

  /** One field changed: the rest of the form is kept, and the last "Saved" no longer applies. */
  function change<K extends keyof GeneralForm>(key: K, value: GeneralForm[K]) {
    setForm((current) => (current ? { ...current, [key]: value } : current));
    setSaved(false);
  }

  async function save() {
    if (!form || !loaded || busy) return;
    setSaved(false);
    const fieldError = validateGeneral(form, loaded);
    if (fieldError) {
      setError(fieldError);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      showStored(await saveChangedGroups(form, loaded));
      setSaved(true);
      // The Usage page shows these caps; its cached read is now out of date.
      void invalidateLive(client, usageKey);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="content">
      <div className="card">
        <div className="prov-head">
          <h2 className="prov-title">General</h2>
        </div>
        <div style={{ padding: '4px 18px 18px' }}>
          {!form ? (
            error ?? readError ? <p className="prov-error">{error ?? readError}</p> : <p className="prov-sub">Loading…</p>
          ) : (
            <>
              <h3 className="settings-group">Code review</h3>
              <ReviewFields value={form.review} disabled={busy} onChange={(v) => change('review', v)} />
              <ReviewDiffLimitField
                value={form.diffLimit}
                disabled={busy}
                invalidStored={loaded?.diffLimitInvalid === true}
                onChange={(v) => change('diffLimit', v)}
              />
              <ReviewMaxAgentsField
                value={form.maxAgents}
                disabled={busy}
                invalidStored={loaded?.maxAgentsInvalid === true}
                onChange={(v) => change('maxAgents', v)}
              />

              <h3 className="settings-group">Automatic restart</h3>
              <AutomaticRestartFields
                value={form.restart}
                disabled={busy}
                invalidStored={loaded?.restartInvalid === true}
                onChange={(v) => change('restart', v)}
              />

              <h3 className="settings-group">Factory</h3>
              <CheckLogLimitField
                value={form.checkLog}
                disabled={busy}
                invalidStored={loaded?.checkLogInvalid === true}
                onChange={(v) => change('checkLog', v)}
              />

              <h3 className="settings-group">Conversation</h3>
              <ConversationFields
                value={form.conversation}
                disabled={busy}
                onChange={(v) => change('conversation', v)}
              />

              <h3 className="settings-group">Limits</h3>
              <CapFields value={form.caps} disabled={busy} onChange={(v) => change('caps', v)} />

              <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginTop: 18 }}>
                <button type="button" className="btn" disabled={busy} onClick={() => void save()}>
                  {busy ? 'Saving…' : 'Save'}
                </button>
                {saved && !busy && <div className="modal-msg modal-ok">Saved</div>}
              </div>
              {error && <p className="prov-error">{error}</p>}
            </>
          )}
        </div>
      </div>
      <BuildStoreCard />
    </section>
  );
}

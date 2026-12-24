import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import FactoryStep from './FactoryStep';
import { writeLive } from '../../../liveCache';
import { fixSettingsKey, saveFixSettings, type FixSetting } from './fixSettingsApi';

interface Props {
  repositoryId: string;
  setting: FixSetting;
  open: string | null;
  setOpen: (open: string | null) => void;
  changed: (notice?: string) => void;
  /** Re-reads the tab. A save refused for a stale revision can only be retried against the current one. */
  reload: () => void;
}

/**
 * Whether a comment `/fix` on a review finding may start a run. What the run uses is the build setup of step 5, so there
 * is nothing else to choose here. The save is taken also when a fix cannot run yet: the card and the bell then say why.
 */
export default function FixStep({ repositoryId, setting, open, setOpen, changed, reload }: Props) {
  const live = useRef(true);
  useEffect(() => { live.current = true; return () => { live.current = false; }; }, []);
  const [enabled, setEnabled] = useState(setting.enabled);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const editing = open === 'fix';
  const client = useQueryClient();
  // The form speaks for what is ticked, the card for what is saved.
  const on = editing ? enabled : setting.enabled;

  /** From the saved switch each time: a tick that was cancelled must not wait in the form for the next Save. */
  function edit() { setEnabled(setting.enabled); setError(''); setOpen('fix'); }

  async function submit() {
    setSaving(true); setError('');
    try {
      const saved = await saveFixSettings(repositoryId, { expectedRevision: setting.revision, enabled });
      writeLive(client, fixSettingsKey(repositoryId), saved);
      if (live.current) changed(`/fix is ${enabled ? 'on' : 'off'} for this repository.`);
    } catch (failure) { if (live.current) setError(String(failure instanceof Error ? failure.message : failure)); }
    finally { if (live.current) setSaving(false); }
  }

  return <FactoryStep number={8} question="Fix on a comment" term="/fix" state={editing ? 'editing' : 'done'}
    actions={!editing && <button className="btn-ghost sm" type="button" disabled={open !== null} onClick={edit}>Change</button>}>
    <div className="factory-row"><b>{setting.enabled ? 'on' : 'off'}</b></div>
    <p className="factory-note">A person answers a review finding with /fix, and an agent fixes it on the pull request’s branch. Push access
      allows a person to use it, unless this repository allows or denies that person by name.
      It uses the build setup of step 5: its harness, model, thinking level, agent image and payment.</p>
    {editing && <fieldset className="form-lock factory-form" aria-label="Set whether /fix may run" disabled={saving}>
      <label className="field-check"><input type="checkbox" checked={enabled} onChange={event => setEnabled(event.target.checked)} />
        <span>Allow /fix on this repository</span></label>
      {on && <Problem setting={setting} />}
      {error && <p className="prov-error" role="alert">{error}</p>}
      {error.includes('Reload it') && <div className="prov-actions">
        <button className="btn-ghost sm" type="button" onClick={reload}>Reload the saved setting</button></div>}
      <div className="prov-actions">
        <button className="btn" type="button" disabled={saving} onClick={() => void submit()}>{saving ? 'Saving…' : 'Save /fix'}</button>
        <button className="btn-ghost" type="button" disabled={saving} onClick={() => setOpen(null)}>Cancel</button></div>
    </fieldset>}
    {!editing && on && <Problem setting={setting} />}
  </FactoryStep>;
}

function Problem({ setting }: { setting: FixSetting }) {
  if (!setting.checked) {
    return <p className="factory-note" role="status">Whether a /fix can run now could not be read. Reload the page to check again.</p>;
  }
  return setting.problem ? <p className="prov-error" role="status">Every /fix is refused now. {setting.problem}</p> : null;
}

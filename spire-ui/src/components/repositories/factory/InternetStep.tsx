import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import SettingField from '../../SettingField';
import FactoryStep from './FactoryStep';
import { writeLive } from '../../../liveCache';
import { agentInternetKey, saveAgentInternet, type AgentInternetSetting, type InternetMode } from './agentInternetApi';

interface Props {
  repositoryId: string;
  setting: AgentInternetSetting;
  open: string | null;
  setOpen: (open: string | null) => void;
  changed: (notice?: string) => void;
  /** Re-reads the tab. A save refused for a stale revision can only be retried against the current one. */
  reload: () => void;
}

const CHOICES: Record<InternetMode, string> = {
  installed: 'As installed: no setting, the run worker decides',
  off: 'Off: only what the agent itself needs to reach its model',
  hosts: 'List: the agent’s own hosts and the ones named here',
  open: 'Open: every site',
};
const SHORT: Record<InternetMode, string> = { installed: 'as installed', off: 'off', hosts: 'a list of hosts', open: 'open' };
const lines = (typed: string) => typed.split('\n').map(line => line.trim()).filter(line => line !== '');

/**
 * What the agent of a run that writes code may open on the internet, and the check commands that run that code.
 * Reviews, specifications and plans never get it, so the card says so: an operator who opens it must not think a
 * stranger's pull request gets it too.
 */
export default function InternetStep({ repositoryId, setting, open, setOpen, changed, reload }: Props) {
  const live = useRef(true);
  useEffect(() => { live.current = true; return () => { live.current = false; }; }, []);
  const [mode, setMode] = useState(setting.mode);
  const [hosts, setHosts] = useState(setting.hosts.join('\n'));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const editing = open === 'internet';
  const client = useQueryClient();

  async function submit() {
    setSaving(true); setError('');
    try {
      const saved = await saveAgentInternet(repositoryId, { expectedRevision: setting.revision, mode, hosts: mode === 'hosts' ? lines(hosts) : [] });
      writeLive(client, agentInternetKey(repositoryId), saved);
      if (live.current) changed(`Agent internet saved: ${SHORT[mode]}.`);
    } catch (failure) { if (live.current) setError(String(failure instanceof Error ? failure.message : failure)); }
    finally { if (live.current) setSaving(false); }
  }

  return <FactoryStep number={6} question="What it may open" term="agent internet" state={editing ? 'editing' : 'done'}
    actions={!editing && <button className="btn-ghost sm" type="button" disabled={open !== null} onClick={() => setOpen('internet')}>Change</button>}>
    <div className="factory-row"><b>{SHORT[setting.mode]}{setting.hosts.length > 0 && <> · {setting.hosts.join(', ')}</>}</b></div>
    <p className="factory-note">For fixes, manual runs, builds and a build’s check commands. Reviews, specifications and plans never get it. The run page lists every site a run asked for, not yet the sites of a check command.</p>
    <p className="factory-note">Check commands with no choice here have no internet on Kubernetes and keep the host’s network on Docker. Off closes them on both.</p>
    {editing && <fieldset className="form-lock factory-form" aria-label="Set what the agent may open" disabled={saving}>
      <fieldset className="factory-form" aria-label="Internet access">
        <legend className="field-label">Internet access</legend>
        {(Object.keys(CHOICES) as InternetMode[]).map(choice => <label key={choice} className="field-check">
          <input type="radio" name={`agent-internet-${repositoryId}`} value={choice} checked={mode === choice} onChange={() => setMode(choice)} />
          <span>{CHOICES[choice]}</span></label>)}
      </fieldset>
      {mode === 'hosts' && <>
        <SettingField label="Hosts" scope="agent internet" hint="One per line, at most 50. *.example.com means every name below example.com. No address, port or path.">
          <textarea aria-label="Hosts" rows={4} value={hosts} placeholder="registry.npmjs.org" onChange={event => setHosts(event.target.value)} /></SettingField>
        <p className="factory-note">A list makes it harder to send code out, not impossible: a site that takes uploads, or serves anyone’s content, is open for both.</p></>}
      {mode === 'open' && <p className="prov-error">An agent that a ticket or a file misleads can send this repository’s code to any site.
        On Docker that includes private addresses the host can reach; on Kubernetes it does not.
        Where the agent holds its own model key, as on Docker by default, it can send that too.</p>}
      <p className="factory-note">A run worker that cannot do this refuses the run and says why. After a change, a plan the
        factory wrote and that still waits must be written again. A task copied from its ticket keeps what its decision shows
        until you prepare it again.</p>
      {error && <p className="prov-error" role="alert">{error}</p>}
      {error.includes('Reload it') && <div className="prov-actions">
        <button className="btn-ghost sm" type="button" onClick={reload}>Reload the saved setting</button></div>}
      <div className="prov-actions">
        <button className="btn" type="button" disabled={saving || (mode === 'hosts' && lines(hosts).length === 0)} onClick={() => void submit()}>
          {saving ? 'Saving…' : 'Save internet access'}</button>
        <button className="btn-ghost" type="button" disabled={saving} onClick={() => setOpen(null)}>Cancel</button></div>
    </fieldset>}
  </FactoryStep>;
}

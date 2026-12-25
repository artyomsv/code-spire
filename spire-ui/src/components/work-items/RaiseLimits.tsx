import { useState } from 'react';
import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import SidePanel from '../SidePanel';
import RaiseLimitsForm from './RaiseLimitsForm';
import { raiseSubtitle } from './raiseLimitsText';
import { useLimitRaise, type RaiseLimitsProps, type RaisePanelProps } from './useLimitRaise';

function RaisePanel(props: RaisePanelProps) {
  const { item, onClose } = props;
  const { query, preview, form, busy, error, isReady, submit } = useLimitRaise(props);
  return <SidePanel title="Raise limits" subtitle={raiseSubtitle(preview)} busy={busy} onClose={onClose} wide actions={<>
    <button className="btn" type="button" disabled={busy || !isReady} onClick={() => void submit()}>{busy ? 'Raising limits…' : 'Raise limits and continue'}</button>
    <button className="btn-ghost" type="button" disabled={busy} onClick={onClose}>Cancel</button></>}>
    {query.isError ? <>
      <p className="prov-error" role="alert">{query.error.message}</p>
      <div className="prov-actions"><button className="btn-ghost sm" type="button" disabled={query.isFetching} onClick={() => void query.refetch()}>Read again</button></div>
    </> : form ? <RaiseLimitsForm form={form} buildKeptUntil={item.limitStop?.buildKeptUntil} />
      : <p className="factory-note" role="status" aria-busy="true">Reading the current limits…</p>}
    {error && !query.isError && <p className="prov-error" role="alert">{error}</p>}
  </SidePanel>;
}

/**
 * Raises the limits of an item that stopped at one, and continues it (artyomsv/code-spire#755). The panel stays open
 * when a live update changes the item under it: the server then refuses the old numbers, and the panel reads them again.
 */
export default function RaiseLimits({ item, started, changed }: RaiseLimitsProps) {
  const { me } = useMe();
  const [open, setOpen] = useState(false);
  if (!canAdminister(me) || !item.limitStop && !open) return null;
  return <div className="work-actions">
    {item.limitStop && <div className="prov-actions"><button className="btn sm" type="button" onClick={() => setOpen(true)}>Raise limits</button></div>}
    {open && <RaisePanel item={item} started={started} changed={changed} onClose={() => setOpen(false)} />}
  </div>;
}

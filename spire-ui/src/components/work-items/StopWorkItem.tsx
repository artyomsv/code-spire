import { useId, useState } from 'react';
import { useIsMutating, useMutation } from '@tanstack/react-query';
import { stopLand, type WorkItemDetail } from '../../api';
import ConfirmDialog from '../ConfirmDialog';
import SettingField from '../SettingField';
import { workRefusal } from './workReasons';

const stopKey = (id: string) => ['stop-work-item', id];

/** A live revision can replace the controls while the previous request is still pending. */
export function useStoppingWorkItem(id: string) {
  return useIsMutating({ mutationKey: stopKey(id) }) > 0;
}

interface StopRequest { item: WorkItemDetail; note: string }

interface Props {
  item: WorkItemDetail;
  disabled: boolean;
  started: () => number;
  changed: (notice: string | undefined, started: number) => void;
}

/** Keyed by item and revision so a new snapshot always requires a new confirmation. */
export default function StopWorkItem({ item, disabled, started, changed }: Props) {
  const label = item.land?.handedOver ? 'Stop land' : 'Stop work item';
  const input = useId(), hint = useId();
  const [note, setNote] = useState('');
  const [confirmation, setConfirmation] = useState<StopRequest | null>(null);
  const stop = useMutation({
    mutationKey: stopKey(item.id),
    mutationFn: async (request: StopRequest) => {
      const outcome = await stopLand(request.item, request.note);
      if (outcome.detail) throw new Error(workRefusal(outcome.reason, outcome.detail));
    },
  });

  return <>
    <details className="stop-fold"><summary>{item.land?.handedOver ? 'Stop land and leave the pull request open' : 'Stop this work item'}</summary>
    <SettingField label="Stop note" inputId={input} scope="work item" hint="Required. The reason for stopping is recorded with your identity in Full history.">
      <textarea id={input} required disabled={disabled || !!confirmation} value={note}
        aria-describedby={!note.trim() ? hint : undefined} onChange={event => setNote(event.target.value)} />
    </SettingField>
    {!note.trim() && <p id={hint} className="prov-sub">Write a stop note to unlock {label}.</p>}
    <div className="prov-actions">
      <button className="btn-ghost danger sm" type="button" disabled={disabled || !!confirmation || !note.trim()}
        aria-describedby={!note.trim() ? hint : undefined} onClick={() => setConfirmation({ item, note: note.trim() })}>
        {label}
      </button>
    </div></details>
    {confirmation && <ConfirmDialog title="Stop this work item?" confirmLabel="Confirm stop" busyLabel="Stopping…" danger
      message={<>
        <p>Work on {confirmation.item.issueKey} (revision {confirmation.item.revision}) will stop.
          Any open pull request will stay open. A merge already sent can still finish.</p>
        <p>Stop note: <q>{confirmation.note}</q></p>
      </>}
      onClose={() => setConfirmation(null)}
      onConfirm={async () => {
        if (disabled || stop.isPending || confirmation.note !== note.trim()) return;
        const number = started();
        await stop.mutateAsync(confirmation);
        changed(undefined, number);
      }} />}
  </>;
}

import { useState } from 'react';
import { useClockTick } from '../../hooks/useClockTick';
import ConfirmDialog from '../ConfirmDialog';
import { memberState } from '../harnessCredentialState';
import { isPastReset, type KeyView } from './aiProvidersApi';
import KeyBudgetMeter, { SPENT_LABEL } from './KeyBudgetMeter';
import { useKeyActions, type KeyActions } from './useKeyActions';

const when = (value: string | null) => (value ? new Date(value).toLocaleString() : '—');

interface ProviderKeysTableProps {
  providerId: string;
  providerOn: boolean;
  keys: KeyView[];
  /** This visit's read answered, so a row may be edited or deleted. */
  current: boolean;
  onEdit: (key: KeyView) => void;
  /** A check of this key passed. */
  onPassed: (keyId: string) => void;
}

function KeyState({ item, providerOn }: { item: KeyView; providerOn: boolean }) {
  const shown = memberState({
    enabled: item.enabled, rateLimitedUntil: item.rateLimitedUntil, rejectedAt: item.rejectedAt,
    budgetReached: item.budget.reached && !isPastReset(item.budget), providerOff: !providerOn,
  });
  return (
    <>
      <span className={shown.tone}>{shown.until ? `${shown.label} until ${when(shown.until)}` : shown.label}</span>
      {item.rejectedAt && <div className="prov-sub">since {when(item.rejectedAt)}</div>}
    </>
  );
}

interface RowActionsProps {
  item: KeyView;
  current: boolean;
  actions: KeyActions;
  onEdit: (key: KeyView) => void;
  onDelete: (key: KeyView) => void;
}

function RowActions({ item, current, actions, onEdit, onDelete }: RowActionsProps) {
  const { label } = item;
  const checking = actions.checking === item.id;
  return (
    <div className="prov-actions">
      <button className="btn-ghost sm" type="button" disabled={actions.busy || !current}
        aria-label={`Edit ${label}`} onClick={() => onEdit(item)}>Edit</button>
      <button className="btn-ghost sm" type="button" disabled={actions.busy}
        aria-label={checking ? `Checking… ${label}` : `Check ${label}`} onClick={() => void actions.check(item)}>
        {checking ? 'Checking…' : 'Check'}
      </button>
      {item.rejectedAt && (
        <button className="btn-ghost sm" type="button" disabled={actions.busy}
          aria-label={`Clear rejection of ${label}`} onClick={() => void actions.clearRejection(item)}>
          Clear rejection
        </button>
      )}
      {item.enabled ? (
        <button className="btn-ghost sm" type="button" disabled={actions.busy}
          aria-label={`Switch off ${label}`} onClick={() => void actions.switchOff(item)}>Switch off</button>
      ) : (
        <>
          <button className="btn-ghost sm" type="button" disabled={actions.busy}
            aria-label={`Switch on ${label}`} onClick={() => void actions.switchOn(item)}>Switch on</button>
          <button className="btn-ghost sm danger" type="button" disabled={actions.busy || !current}
            aria-label={`Delete ${label}`} onClick={() => onDelete(item)}>Delete</button>
        </>
      )}
    </div>
  );
}

/** One provider's keys, each with its state, what it spent and its actions. */
export default function ProviderKeysTable({ providerId, providerOn, keys, current, onEdit, onPassed }: ProviderKeysTableProps) {
  const actions = useKeyActions(providerId, onPassed);
  const [deleting, setDeleting] = useState<KeyView | null>(null);
  // A rest ends and a budget resets by the clock, with no new read to say so.
  useClockTick(keys.length > 0);
  const { outcome } = actions;
  return (
    <>
      {outcome && (outcome.bad
        ? <p className="prov-error ai-line" role="alert">{outcome.text}</p>
        : <p className="prov-note" role="status">{outcome.text}</p>)}
      {keys.length === 0 ? (
        <p className="prov-note">No key yet. Reviews and runs on this provider are refused until you add one.</p>
      ) : (
        <div className="prov-scroll">
          <table className="prov-table ai-keys">
            <thead>
              <tr>
                <th scope="col">Key</th>
                <th scope="col">State</th>
                <th scope="col">{SPENT_LABEL}</th>
                <th scope="col">Last used</th>
                <th scope="col" className="cell-r">Actions</th>
              </tr>
            </thead>
            <tbody>
              {keys.map(item => (
                <tr key={item.id}>
                  <th scope="row">{item.label}</th>
                  <td><KeyState item={item} providerOn={providerOn} /></td>
                  <td><KeyBudgetMeter budget={item.budget} /></td>
                  <td className="nowrap">{when(item.lastUsedAt)}</td>
                  <td className="cell-r">
                    <RowActions item={item} current={current} actions={actions} onEdit={onEdit} onDelete={setDeleting} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {deleting && (
        // A refusal is said above the table, where every other action of a key says what happened.
        <ConfirmDialog title={`Delete “${deleting.label}”?`} danger confirmLabel="Delete" busyLabel="Deleting…"
          message="This cannot be undone. Its stored key is erased for good."
          onConfirm={() => actions.remove(deleting)} onClose={() => setDeleting(null)} />
      )}
    </>
  );
}

import { useState, type ReactNode } from 'react';
import type { LlmProviderView } from '../../api';
import { useClockTick } from '../../hooks/useClockTick';
import { memberState } from '../harnessCredentialState';
import ActionOutcome from './ActionOutcome';
import { isPastReset, type KeyView } from './aiProvidersApi';
import DeleteSecretDialog from './DeleteSecretDialog';
import KeyBudgetMeter, { SPENT_LABEL } from './KeyBudgetMeter';
import { useKeyActions, type KeyActions } from './useKeyActions';

const when = (value: string | null) => (value ? new Date(value).toLocaleString() : '—');

interface ProviderKeysTableProps {
  /** As the card shows it: a check sends the key to this address. */
  provider: Pick<LlmProviderView, 'id' | 'baseUrl' | 'enabled'>;
  keys: KeyView[];
  /** This visit's read answered, so a row may be edited or deleted. */
  current: boolean;
  onEdit: (key: KeyView) => void;
}

function KeyState({ item, providerOn }: { item: KeyView; providerOn: boolean }) {
  const shown = memberState({
    enabled: item.enabled, waitsForCheck: item.waitsForCheck, rateLimitedUntil: item.rateLimitedUntil,
    rejectedAt: item.rejectedAt,
    budgetReached: item.budget.reached && !isPastReset(item.budget), providerOff: !providerOn,
  });
  return (
    <>
      <span className={shown.tone}>{shown.until ? `${shown.label} until ${when(shown.until)}` : shown.label}</span>
      {item.rejectedAt && <div className="prov-sub">since {when(item.rejectedAt)}</div>}
      {item.waitsForCheck && (
        <small className="field-hint">The provider's address changed. Press Check to use this key there.</small>
      )}
    </>
  );
}

interface OffKeyActionsProps {
  item: KeyView;
  current: boolean;
  actions: KeyActions;
  onDelete: (key: KeyView) => void;
}

/** What a switched-off key offers instead of "Switch off". */
function OffKeyActions({ item, current, actions, onDelete }: OffKeyActionsProps) {
  const { label } = item;
  return (
    <>
      <button className="btn-ghost sm" type="button" disabled={actions.busy}
        aria-label={`Switch on ${label}`} onClick={() => void actions.switchOn(item)}>Switch on</button>
      <button className="btn-ghost sm danger" type="button" disabled={actions.busy || !current}
        aria-label={`Delete ${label}`} onClick={() => onDelete(item)}>Delete</button>
    </>
  );
}

interface RowActionsProps extends OffKeyActionsProps {
  onEdit: (key: KeyView) => void;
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
        <OffKeyActions item={item} current={current} actions={actions} onDelete={onDelete} />
      )}
    </div>
  );
}

/** One key. Its actions are the last cell. */
function KeyRow({ item, providerOn, children }: { item: KeyView; providerOn: boolean; children: ReactNode }) {
  return (
    <tr>
      <th scope="row">{item.label}</th>
      <td><KeyState item={item} providerOn={providerOn} /></td>
      <td><KeyBudgetMeter budget={item.budget} /></td>
      <td className="nowrap">{when(item.lastUsedAt)}</td>
      <td className="cell-r">{children}</td>
    </tr>
  );
}

/** The table around the key rows. */
function KeysTable({ children }: { children: ReactNode }) {
  return (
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
        <tbody>{children}</tbody>
      </table>
    </div>
  );
}

/** One provider's keys, each with its state, what it spent and its actions. */
export default function ProviderKeysTable({ provider, keys, current, onEdit }: ProviderKeysTableProps) {
  const actions = useKeyActions(provider);
  const [deleting, setDeleting] = useState<KeyView | null>(null);
  // A rest ends and a budget resets by the clock, with no new read to say so.
  useClockTick(keys.length > 0);
  return (
    <>
      <ActionOutcome outcome={actions.outcome} />
      {keys.length === 0 ? (
        <p className="prov-note">No key yet. Reviews and runs on this provider are refused until you add one.</p>
      ) : (
        <KeysTable>
          {keys.map(item => (
            <KeyRow key={item.id} item={item} providerOn={provider.enabled}>
              <RowActions item={item} current={current} actions={actions} onEdit={onEdit} onDelete={setDeleting} />
            </KeyRow>
          ))}
        </KeysTable>
      )}
      {deleting && (
        <DeleteSecretDialog label={deleting.label} warning="Its stored key is erased for good."
          onDelete={() => actions.remove(deleting)} onClose={() => setDeleting(null)} />
      )}
    </>
  );
}

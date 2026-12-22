import { useId, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import {
  addProviderKey, failureText, invalidateProviderKeys, isPastReset, updateProviderKey, type KeyInput, type KeyView,
} from './aiProvidersApi';
import { utcDay } from './KeyBudgetMeter';

const MILLICENTS_PER_USD = 100_000;
const MILLICENTS_PER_CENT = 1_000;
const BAD_BUDGET = 'Enter an amount above 0 with no more than 2 decimals, or leave it empty.';
const BAD_DAY = 'Enter a day from 1 to 31.';

interface KeyFields {
  label: string;
  apiKey: string;
  budget: string;
  resetDay: string;
}

/** A stored budget as dollars. It keeps every digit, so an amount finer than a cent is never rounded unseen. */
function budgetText(millicents: number | null): string {
  if (millicents === null) return '';
  const whole = Math.floor(millicents / MILLICENTS_PER_USD);
  const fraction = String(millicents % MILLICENTS_PER_USD).padStart(5, '0').replace(/0{1,3}$/, '');
  return `${whole}.${fraction}`;
}

/** The typed dollars as millicents, in whole numbers only. Null is no budget; undefined is not an amount. */
function budgetOf(text: string): number | null | undefined {
  const typed = text.trim();
  if (typed === '') return null;
  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(typed);
  if (!match) return undefined;
  const cents = Number((match[2] ?? '').padEnd(2, '0'));
  const millicents = Number(match[1]) * MILLICENTS_PER_USD + cents * MILLICENTS_PER_CENT;
  // The server takes no budget of 0.
  return millicents > 0 && Number.isSafeInteger(millicents) ? millicents : undefined;
}

function resetDayOf(text: string): number | undefined {
  const day = /^\d{1,2}$/.test(text.trim()) ? Number(text.trim()) : 0;
  return day >= 1 && day <= 31 ? day : undefined;
}

/** What the server gets, or null while a field cannot be sent. */
function inputOf(fields: KeyFields, initial: KeyView | null): KeyInput | null {
  const label = fields.label.trim();
  const apiKey = fields.apiKey.trim() || null;
  const stored = initial?.budget.limitMillicents ?? null;
  // An amount nobody touched goes back as it was read, also one the field would refuse when typed.
  const budgetMillicents = fields.budget === budgetText(stored) ? stored : budgetOf(fields.budget);
  const budgetResetDay = resetDayOf(fields.resetDay);
  if (!label || (!initial && !apiKey) || budgetMillicents === undefined || budgetResetDay === undefined) return null;
  return { label, apiKey, budgetMillicents, budgetResetDay };
}

interface KeyFormProps {
  providerId: string;
  /** Null adds a key. */
  initial: KeyView | null;
  onClose: () => void;
  /** `tested`: a secret went with the save, so the vendor accepted it at the provider's address. */
  onSaved: (saved: KeyView, tested: boolean) => void;
}

/** Adds a key to a provider, or changes one in place. The typed secret lives in this component's state only. */
export default function KeyForm({ providerId, initial, onClose, onSaved }: KeyFormProps) {
  const ids = useId();
  const client = useQueryClient();
  const [fields, setFields] = useState<KeyFields>(() => ({
    label: initial?.label ?? '',
    apiKey: '',
    budget: budgetText(initial?.budget.limitMillicents ?? null),
    resetDay: String(initial?.budget.resetDay ?? 1),
  }));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const patch = (change: Partial<KeyFields>) => setFields(previous => ({ ...previous, ...change }));
  const input = inputOf(fields, initial);
  const badBudget = budgetOf(fields.budget) === undefined
    && fields.budget !== budgetText(initial?.budget.limitMillicents ?? null);
  const badDay = resetDayOf(fields.resetDay) === undefined;

  async function save(wanted: KeyInput) {
    setBusy(true);
    setError(null);
    try {
      const saved = initial
        ? await updateProviderKey(providerId, initial.id, wanted)
        : await addProviderKey(providerId, wanted);
      void invalidateProviderKeys(client, providerId);
      onSaved(saved, wanted.apiKey !== null);
    } catch (failure) {
      setError(failureText(failure));
      setBusy(false);
    }
  }

  const saveLabel = fields.apiKey.trim() ? 'Test and save' : 'Save';
  const actions = <>
    <button type="button" className="btn" disabled={busy || input === null}
      onClick={() => { if (input) void save(input); }}>{busy ? 'Saving…' : saveLabel}</button>
    <button type="button" className="btn-ghost" onClick={onClose} disabled={busy}>Cancel</button>
  </>;
  const reached = initial !== null && initial.budget.reached && !isPastReset(initial.budget);
  return (
    <SidePanel title={initial ? 'Edit key' : 'Add key'} subtitle={reached ? 'Budget reached' : undefined}
      busy={busy} onClose={onClose} actions={actions}>
      <SettingField label="Label" scope="key" inputId={`${ids}-label`} hint="Required. Your own name for it.">
        <input id={`${ids}-label`} maxLength={128} value={fields.label} onChange={e => patch({ label: e.target.value })} />
      </SettingField>
      <SettingField label={initial ? 'New key' : 'API key'} scope="key" inputId={`${ids}-key`}
        hint={initial
          ? 'Optional. A key can only be replaced, never read back. A new one is tested with the vendor before it is saved.'
          : 'Required. It is tested with the vendor before it is saved, stored encrypted, and never shown again.'}>
        <input id={`${ids}-key`} type="password" autoComplete="new-password" value={fields.apiKey}
          placeholder={initial ? 'Leave empty to keep the current key' : ''}
          onChange={e => patch({ apiKey: e.target.value })} />
      </SettingField>
      <div className="field-row-2">
        <SettingField label="Budget (USD)" scope="key" inputId={`${ids}-budget`} hint="Empty means no budget.">
          <input id={`${ids}-budget`} className="mono" inputMode="decimal" value={fields.budget}
            onChange={e => patch({ budget: e.target.value })} />
        </SettingField>
        <SettingField label="Reset day" scope="key" inputId={`${ids}-day`}
          hint="1 to 31. A day after the month's end means the month's last day. The reset is at midnight UTC.">
          <input id={`${ids}-day`} className="mono" inputMode="numeric" value={fields.resetDay}
            onChange={e => patch({ resetDay: e.target.value })} />
        </SettingField>
      </div>
      {badBudget && <div className="modal-msg modal-error" role="alert">{BAD_BUDGET}</div>}
      {badDay && <div className="modal-msg modal-error" role="alert">{BAD_DAY}</div>}
      <small className="field-hint">
        The key stops when spending through Code Spire reaches the budget. It starts again on the reset day, or when you
        raise the budget.
      </small>
      {initial?.keyChangedAt && (
        <small className="field-hint">
          Key last changed on {utcDay(initial.keyChangedAt)}. Older runs used the key before it.
        </small>
      )}
      {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
    </SidePanel>
  );
}

import { useId, useRef, useState, type Ref } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import {
  addProviderKey, failureText, invalidateProviderKeys, isPastReset, updateProviderKey, type KeyInput, type KeyView,
} from './aiProvidersApi';
import KeyBudgetFields from './KeyBudgetFields';
import { utcDay } from './KeyBudgetMeter';
import { fieldsOf, settingsOf, type KeyFields, type KeySettings } from './keyFields';
import SaveActions from './SaveActions';

interface KeySaveProps {
  providerId: string;
  /** Null adds a key. */
  initial: KeyView | null;
  /** `tested`: a secret went with the save, so the vendor accepted it at the provider's address. */
  onSaved: (saved: KeyView, tested: boolean) => void;
}

interface KeyFormProps extends KeySaveProps {
  onClose: () => void;
}

/** The save of a key, and the input its secret is read from at that moment. */
function useKeySave({ providerId, initial, onSaved }: KeySaveProps) {
  const client = useQueryClient();
  const secret = useRef<HTMLInputElement>(null);
  const [secretTyped, setSecretTyped] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save(settings: KeySettings) {
    const wanted: KeyInput = { ...settings, apiKey: secret.current?.value.trim() || null };
    setBusy(true);
    setError(null);
    try {
      const saved = initial
        ? await updateProviderKey(providerId, initial.id, wanted)
        : await addProviderKey(providerId, wanted);
      if (secret.current) secret.current.value = '';
      setSecretTyped(false);
      void invalidateProviderKeys(client, providerId);
      onSaved(saved, wanted.apiKey !== null);
    } catch (failure) {
      setError(failureText(failure));
      setBusy(false);
    }
  }
  return { secret, secretTyped, setSecretTyped, busy, error, save };
}

interface SecretFieldProps {
  editing: boolean;
  inputRef: Ref<HTMLInputElement>;
  onTyped: (typed: boolean) => void;
}

function SecretField({ editing, inputRef, onTyped }: SecretFieldProps) {
  const id = useId();
  return (
    <SettingField label={editing ? 'New key' : 'API key'} scope="key" inputId={id}
      hint={editing
        ? 'Optional. A key can only be replaced, never read back. A new one is tested with the vendor before it is saved.'
        : 'Required. It is tested with the vendor before it is saved, stored encrypted, and never shown again.'}>
      <input id={id} type="password" autoComplete="new-password" ref={inputRef}
        placeholder={editing ? 'Leave empty to keep the current key' : ''}
        onChange={e => onTyped(e.target.value.trim() !== '')} />
    </SettingField>
  );
}

/** Adds a key to a provider, or changes one in place. A typed secret stays in its input: state knows only that it is there. */
export default function KeyForm({ providerId, initial, onClose, onSaved }: KeyFormProps) {
  const labelId = useId();
  const [fields, setFields] = useState<KeyFields>(() => fieldsOf(initial));
  const patch = (change: Partial<KeyFields>) => setFields(previous => ({ ...previous, ...change }));
  const { secret, secretTyped, setSecretTyped, busy, error, save } = useKeySave({ providerId, initial, onSaved });
  const settings = settingsOf(fields, initial, secretTyped);
  const reached = initial !== null && initial.budget.reached && !isPastReset(initial.budget);
  const actions = <SaveActions label={secretTyped ? 'Test and save' : 'Save'} busy={busy} blocked={settings === null}
    onSave={() => { if (settings) void save(settings); }} onClose={onClose} />;
  return (
    <SidePanel title={initial ? 'Edit key' : 'Add key'} subtitle={reached ? 'Budget reached' : undefined}
      busy={busy} onClose={onClose} actions={actions}>
      <SettingField label="Label" scope="key" inputId={labelId} hint="Required. Your own name for it.">
        <input id={labelId} maxLength={128} value={fields.label} onChange={e => patch({ label: e.target.value })} />
      </SettingField>
      <SecretField editing={initial !== null} inputRef={secret} onTyped={setSecretTyped} />
      <KeyBudgetFields fields={fields} initial={initial} onPatch={patch} />
      {initial?.keyChangedAt && (
        <small className="field-hint">
          Key last changed on {utcDay(initial.keyChangedAt)}. Older runs used the key before it.
        </small>
      )}
      {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
    </SidePanel>
  );
}

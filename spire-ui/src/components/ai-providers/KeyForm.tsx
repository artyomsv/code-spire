import { useId, useRef, useState, type Ref } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import type { LlmProviderView } from '../../api';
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
  provider: Pick<LlmProviderView, 'id' | 'baseUrl'>;
  /** Null adds a key. */
  initial: KeyView | null;
  /** `tested`: a secret went with the save, so the vendor accepted it at the provider's address. */
  onSaved: (saved: KeyView, tested: boolean) => void;
}

interface KeyFormProps extends KeySaveProps {
  onClose: () => void;
}

const send = (providerId: string, initial: KeyView | null, wanted: KeyInput) =>
  (initial ? updateProviderKey(providerId, initial.id, wanted) : addProviderKey(providerId, wanted));

/** The save of a key, and the input its secret is read from at that moment. */
function useKeySave({ provider, initial, onSaved }: KeySaveProps) {
  const client = useQueryClient();
  // The address when the form opened: a key typed for it must not follow the provider to one a later read brings.
  const [address] = useState(provider.baseUrl);
  const secret = useRef<HTMLInputElement>(null);
  const [secretTyped, setSecretTyped] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save(settings: KeySettings) {
    const apiKey = secret.current?.value.trim() || null;
    const wanted: KeyInput = { ...settings, apiKey, baseUrl: apiKey === null ? null : address };
    setBusy(true);
    setError(null);
    try {
      const saved = await send(provider.id, initial, wanted);
      if (secret.current) secret.current.value = '';
      setSecretTyped(false);
      void invalidateProviderKeys(client, provider.id);
      onSaved(saved, apiKey !== null);
    } catch (failure) {
      setError(failureText(failure));
      setBusy(false);
    }
  }
  return { address, secret, secretTyped, setSecretTyped, busy, error, save };
}

interface SecretFieldProps {
  editing: boolean;
  /** Where the typed key goes. */
  address: string;
  inputRef: Ref<HTMLInputElement>;
  onTyped: (typed: boolean) => void;
}

function SecretField({ editing, address, inputRef, onTyped }: SecretFieldProps) {
  const id = useId();
  return (
    <SettingField label={editing ? 'New key' : 'API key'} scope="key" inputId={id}
      hint={editing
        ? 'Optional. A key can only be replaced, never read back. A new one is tested with the vendor before it is saved.'
        : 'Required. It is tested with the vendor before it is saved, stored encrypted, and never shown again.'}>
      <input id={id} type="password" autoComplete="new-password" ref={inputRef} aria-describedby={`${id}-address`}
        placeholder={editing ? 'Leave empty to keep the current key' : ''}
        onChange={e => onTyped(e.target.value.trim() !== '')} />
      <small id={`${id}-address`} className="field-hint ai-address">The key you enter is sent to {address}</small>
    </SettingField>
  );
}

function KeyChangedNote({ keyChangedAt }: { keyChangedAt: string }) {
  return (
    <small className="field-hint">
      Key last changed on {utcDay(keyChangedAt)}. Older runs used the key before it.
    </small>
  );
}

/** Adds a key to a provider, or changes one in place. A typed secret stays in its input: state knows only that it is there. */
export default function KeyForm({ provider, initial, onClose, onSaved }: KeyFormProps) {
  const labelId = useId();
  const [fields, setFields] = useState<KeyFields>(() => fieldsOf(initial));
  const patch = (change: Partial<KeyFields>) => setFields(previous => ({ ...previous, ...change }));
  const { address, secret, secretTyped, setSecretTyped, busy, error, save } = useKeySave({ provider, initial, onSaved });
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
      <SecretField editing={initial !== null} address={address} inputRef={secret} onTyped={setSecretTyped} />
      <KeyBudgetFields fields={fields} initial={initial} onPatch={patch} />
      {initial?.keyChangedAt && <KeyChangedNote keyChangedAt={initial.keyChangedAt} />}
      {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
    </SidePanel>
  );
}

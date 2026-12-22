import { useRef, useState, type RefObject } from 'react';
import { createLlmProvider, updateLlmProvider, type LlmModelView, type LlmProviderView } from '../../api';
import SidePanel from '../SidePanel';
import { failureText } from './aiProvidersApi';
import { fieldsOf, inputOf, movesAddress, type ProviderFields } from './providerFields';
import { AnswerFields, ConnectionFields, DefaultModelFields, FirstKeyField } from './ProviderFormFields';
import SaveActions from './SaveActions';

/** The input of the first key, and whether a change of the form emptied it. */
function useTypedKey() {
  const input = useRef<HTMLInputElement>(null);
  const [cleared, setCleared] = useState(false);

  /** A typed key belongs to the vendor and address it was typed for: the save would send it to the new one. */
  function clear() {
    if (!input.current?.value) return;
    input.current.value = '';
    setCleared(true);
  }
  return { input, cleared, clear, typed: () => setCleared(false) };
}

interface ProviderSaveProps {
  /** Null adds a provider, with its first key. */
  initial: LlmProviderView | null;
  onSaved: (saved: LlmProviderView) => Promise<void>;
}

function useProviderSave({ initial, onSaved }: ProviderSaveProps, keyInput: RefObject<HTMLInputElement | null>) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save(fields: ProviderFields) {
    setBusy(true);
    setError(null);
    try {
      const input = inputOf(fields, initial, keyInput.current?.value ?? '');
      const saved = initial ? await updateLlmProvider(initial.id, input) : await createLlmProvider(input);
      if (keyInput.current) keyInput.current.value = '';
      await onSaved(saved);
    } catch (failure) {
      setError(failureText(failure));
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, save };
}

interface ProviderFormProps extends ProviderSaveProps {
  models: LlmModelView[];
  /** Replacing an enabled default needs the new default's model in the same request (the server refuses it otherwise). */
  hasEnabledDefault: boolean;
  onClose: () => void;
}

/**
 * Adds a provider or changes its connection. Its keys are changed in its card, so an edit has no key field. A typed key
 * stays in its input and never enters React state.
 */
export default function ProviderForm({ initial, models, hasEnabledDefault, onClose, onSaved }: ProviderFormProps) {
  const [fields, setFields] = useState(() => fieldsOf(initial));
  const patch = (change: Partial<ProviderFields>) => setFields(previous => ({ ...previous, ...change }));
  const typedKey = useTypedKey();
  const { busy, error, save } = useProviderSave({ initial, onSaved }, typedKey.input);
  const editing = initial !== null;
  const modelRequired = !editing && fields.isDefault && hasEnabledDefault;
  const actions = <SaveActions label={editing ? 'Save changes' : 'Add provider'} busy={busy}
    blocked={modelRequired && fields.defaultModel === ''} onSave={() => void save(fields)} onClose={onClose} />;
  return (
    <SidePanel title={editing ? 'Edit LLM provider' : 'Add LLM provider'} busy={busy} onClose={onClose} actions={actions}>
      <ConnectionFields fields={fields} editing={editing} onPatch={patch} onDestinationChange={typedKey.clear} />
      {movesAddress(fields, initial) && (
        <p className="field-hint" role="status">
          After you save this address, no key of this provider is used until you press Check on it.
        </p>
      )}
      {!editing && <FirstKeyField inputRef={typedKey.input} cleared={typedKey.cleared} onTyped={typedKey.typed} />}
      <AnswerFields fields={fields} onPatch={patch} />
      {!editing && <DefaultModelFields fields={fields} models={models} modelRequired={modelRequired} onPatch={patch} />}
      {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
    </SidePanel>
  );
}

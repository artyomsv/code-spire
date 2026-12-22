import { useId, useRef, useState } from 'react';
import {
  createLlmProvider, updateLlmProvider, type LlmModelView, type LlmProviderInput, type LlmProviderView, type LlmType,
} from '../../api';
import { vendorModelOptions } from '../../llmModelOptions';
import Select from '../Select';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import { failureText } from './aiProvidersApi';

const LLM_TYPES: LlmType[] = ['openai', 'anthropic', 'gemini'];
const DEFAULT_BASE_URLS: Record<string, string> = {
  openai: 'https://api.openai.com/v1',
  anthropic: 'https://api.anthropic.com/v1',
  gemini: 'https://generativelanguage.googleapis.com/v1beta',
};

/** The default API base URL for a provider type ('' when unknown). */
export function defaultBaseUrl(type: string): string {
  return DEFAULT_BASE_URLS[type] ?? '';
}

interface ProviderFields {
  name: string;
  type: LlmType;
  baseUrl: string;
  temperature: string;
  maxTokens: string;
  isDefault: boolean;
  defaultModel: string;
}

function fieldsOf(provider: LlmProviderView | null): ProviderFields {
  return {
    name: provider?.name ?? '',
    type: provider?.type ?? 'openai',
    baseUrl: provider?.baseUrl ?? defaultBaseUrl('openai'),
    temperature: String(provider?.temperature ?? 0.2),
    maxTokens: provider?.maxTokens != null ? String(provider.maxTokens) : '',
    isDefault: provider?.isDefault ?? false,
    defaultModel: '',
  };
}

/** What the server gets. An edit carries no key and no default: both have actions of their own. */
function inputOf(fields: ProviderFields, initial: LlmProviderView | null, apiKey: string): LlmProviderInput {
  const input: LlmProviderInput = {
    name: fields.name.trim(),
    type: fields.type,
    baseUrl: fields.baseUrl.trim(),
    temperature: fields.temperature.trim() === '' ? undefined : Number(fields.temperature),
    maxTokens: fields.maxTokens.trim() === '' ? null : Number(fields.maxTokens),
    enabled: initial?.enabled ?? true,
  };
  if (initial) return input;
  return {
    ...input,
    apiKey: apiKey.trim() || undefined,
    isDefault: fields.isDefault,
    defaultModel: fields.isDefault && fields.defaultModel ? fields.defaultModel : undefined,
  };
}

function modelHint(offered: number, type: LlmType, required: boolean): string {
  if (offered === 0) return `No enabled ${type} models. Add one on the Models tab first.`;
  return required
    ? 'Required: it replaces the current default model, together with the default provider.'
    : 'Written with the default provider; leave empty to choose it later.';
}

interface ProviderFormProps {
  /** Null adds a provider, with its first key. */
  initial: LlmProviderView | null;
  models: LlmModelView[];
  /** Replacing an enabled default needs the new default's model in the same request (the server refuses it otherwise). */
  hasEnabledDefault: boolean;
  onClose: () => void;
  onSaved: (saved: LlmProviderView) => Promise<void>;
}

/**
 * Adds a provider or changes its connection. Its keys are changed in its card, so an edit has no key field. A typed key
 * stays in its input and never enters React state.
 */
export default function ProviderForm({ initial, models, hasEnabledDefault, onClose, onSaved }: ProviderFormProps) {
  const ids = useId();
  const [fields, setFields] = useState(() => fieldsOf(initial));
  const secret = useRef<HTMLInputElement>(null);
  /** A change of vendor or address emptied the key field, so the form says why. */
  const [keyCleared, setKeyCleared] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const editing = initial !== null;
  const patch = (change: Partial<ProviderFields>) => setFields(previous => ({ ...previous, ...change }));
  const typeModels = vendorModelOptions(models, fields.type);
  const modelRequired = !editing && fields.isDefault && hasEnabledDefault;

  /** A typed key belongs to the vendor and address it was typed for: the save would send it to the new one. */
  function clearKey() {
    if (!secret.current?.value) return;
    secret.current.value = '';
    setKeyCleared(true);
  }

  function chooseType(type: LlmType) {
    if (type !== fields.type) clearKey();
    const untouched = !fields.baseUrl.trim() || Object.values(DEFAULT_BASE_URLS).includes(fields.baseUrl);
    patch({ type, defaultModel: '', ...(untouched ? { baseUrl: defaultBaseUrl(type) } : {}) });
  }

  async function save() {
    setBusy(true);
    setError(null);
    try {
      const input = inputOf(fields, initial, secret.current?.value ?? '');
      const saved = initial ? await updateLlmProvider(initial.id, input) : await createLlmProvider(input);
      if (secret.current) secret.current.value = '';
      await onSaved(saved);
    } catch (failure) {
      setError(failureText(failure));
    } finally {
      setBusy(false);
    }
  }

  const saveLabel = editing ? 'Save changes' : 'Add provider';
  const actions = <>
    <button type="button" className="btn" disabled={busy || (modelRequired && fields.defaultModel === '')}
      onClick={() => void save()}>{busy ? 'Saving…' : saveLabel}</button>
    <button type="button" className="btn-ghost" onClick={onClose} disabled={busy}>Cancel</button>
  </>;
  return (
    <SidePanel title={editing ? 'Edit LLM provider' : 'Add LLM provider'} busy={busy} onClose={onClose} actions={actions}>
      <SettingField label="Name" scope="provider" inputId={`${ids}-name`} hint="Required. Your own name for this connection.">
        <input id={`${ids}-name`} value={fields.name} onChange={e => patch({ name: e.target.value })} />
      </SettingField>
      <SettingField label="Type" scope="provider"
        hint="The vendor. It cannot change later: add a new provider for another vendor.">
        <Select ariaLabel="Type" value={fields.type} disabled={editing}
          options={LLM_TYPES.map(type => ({ value: type, label: type }))} onChange={type => chooseType(type as LlmType)} />
      </SettingField>
      <SettingField label="Base URL" scope="provider" inputId={`${ids}-url`}
        hint="Required. The API address. After you change it, run Check on each key of this provider.">
        <input id={`${ids}-url`} className="mono" placeholder={defaultBaseUrl(fields.type)} value={fields.baseUrl}
          onChange={e => { clearKey(); patch({ baseUrl: e.target.value }); }} />
      </SettingField>
      {!editing && (
        <SettingField label="API key" scope="provider" inputId={`${ids}-key`}
          hint="Required. The provider's first key. It is tested before it is saved, stored encrypted, and never shown again.">
          <input id={`${ids}-key`} type="password" autoComplete="new-password" ref={secret}
            onChange={() => setKeyCleared(false)} />
        </SettingField>
      )}
      {keyCleared && (
        <small className="field-hint" role="status">
          The key was cleared because the type or the address changed. Enter the key for the new one.
        </small>
      )}
      <SettingField label="Temperature" scope="provider" inputId={`${ids}-temperature`} hint="From 0 to 2.">
        <input id={`${ids}-temperature`} className="mono" inputMode="decimal" value={fields.temperature}
          onChange={e => patch({ temperature: e.target.value })} />
      </SettingField>
      <SettingField label="Max tokens" scope="provider" inputId={`${ids}-tokens`}
        hint="Optional. The most tokens one answer may have. Empty uses the default.">
        <input id={`${ids}-tokens`} className="mono" inputMode="numeric" placeholder="default" value={fields.maxTokens}
          onChange={e => patch({ maxTokens: e.target.value })} />
      </SettingField>
      {!editing && (
        <label className="field-check">
          <input type="checkbox" checked={fields.isDefault} onChange={e => patch({ isDefault: e.target.checked })} />
          <span>Use as the default provider</span>
        </label>
      )}
      {!editing && fields.isDefault && (
        <>
          <SettingField label="Default review model" scope="provider"
            hint="The model a review uses when its repository names no provider.">
            <Select ariaLabel="Default review model" value={fields.defaultModel}
              options={[{ value: '', label: '— select a model —' }, ...typeModels]}
              onChange={defaultModel => patch({ defaultModel })} />
          </SettingField>
          <small className="field-hint">{modelHint(typeModels.length, fields.type, modelRequired)}</small>
        </>
      )}
      {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
    </SidePanel>
  );
}

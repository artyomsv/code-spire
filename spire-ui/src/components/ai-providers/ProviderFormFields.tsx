import { useId, type Ref } from 'react';
import type { LlmModelView, LlmType } from '../../api';
import { vendorModelOptions } from '../../llmModelOptions';
import Select from '../Select';
import SettingField from '../SettingField';
import { defaultBaseUrl, isUntouchedAddress, type ProviderFields } from './providerFields';

const LLM_TYPES: LlmType[] = ['openai', 'anthropic', 'gemini'];

interface FieldsProps {
  fields: ProviderFields;
  onPatch: (change: Partial<ProviderFields>) => void;
}

interface ConnectionFieldsProps extends FieldsProps {
  editing: boolean;
  /** The vendor or the address is another one now. */
  onDestinationChange: () => void;
}

/** The name, the vendor and the address. */
export function ConnectionFields({ fields, editing, onPatch, onDestinationChange }: ConnectionFieldsProps) {
  const ids = useId();

  function chooseType(type: LlmType) {
    if (type !== fields.type) onDestinationChange();
    onPatch({ type, defaultModel: '', ...(isUntouchedAddress(fields.baseUrl) ? { baseUrl: defaultBaseUrl(type) } : {}) });
  }

  return (
    <>
      <SettingField label="Name" scope="provider" inputId={`${ids}-name`} hint="Required. Your own name for this connection.">
        <input id={`${ids}-name`} value={fields.name} onChange={e => onPatch({ name: e.target.value })} />
      </SettingField>
      <SettingField label="Type" scope="provider"
        hint="The vendor. It cannot change later: add a new provider for another vendor.">
        <Select ariaLabel="Type" value={fields.type} disabled={editing}
          options={LLM_TYPES.map(type => ({ value: type, label: type }))} onChange={type => chooseType(type as LlmType)} />
      </SettingField>
      <SettingField label="Base URL" scope="provider" inputId={`${ids}-url`}
        hint="Required. The API address. After you change it, run Check on each key of this provider.">
        <input id={`${ids}-url`} className="mono" placeholder={defaultBaseUrl(fields.type)} value={fields.baseUrl}
          onChange={e => { onDestinationChange(); onPatch({ baseUrl: e.target.value }); }} />
      </SettingField>
    </>
  );
}

interface FirstKeyFieldProps {
  inputRef: Ref<HTMLInputElement>;
  /** A change of vendor or address emptied the field, so the form says why. */
  cleared: boolean;
  onTyped: () => void;
}

export function FirstKeyField({ inputRef, cleared, onTyped }: FirstKeyFieldProps) {
  const id = useId();
  return (
    <>
      <SettingField label="API key" scope="provider" inputId={id}
        hint="Required. The provider's first key. It is tested before it is saved, stored encrypted, and never shown again.">
        <input id={id} type="password" autoComplete="new-password" ref={inputRef} onChange={onTyped} />
      </SettingField>
      {cleared && (
        <small className="field-hint" role="status">
          The key was cleared because the type or the address changed. Enter the key for the new one.
        </small>
      )}
    </>
  );
}

/** How a model of this provider answers. */
export function AnswerFields({ fields, onPatch }: FieldsProps) {
  const ids = useId();
  return (
    <>
      <SettingField label="Temperature" scope="provider" inputId={`${ids}-temperature`} hint="From 0 to 2.">
        <input id={`${ids}-temperature`} className="mono" inputMode="decimal" value={fields.temperature}
          onChange={e => onPatch({ temperature: e.target.value })} />
      </SettingField>
      <SettingField label="Max tokens" scope="provider" inputId={`${ids}-tokens`}
        hint="Optional. The most tokens one answer may have. Empty uses the default.">
        <input id={`${ids}-tokens`} className="mono" inputMode="numeric" placeholder="default" value={fields.maxTokens}
          onChange={e => onPatch({ maxTokens: e.target.value })} />
      </SettingField>
    </>
  );
}

function modelHint(offered: number, type: LlmType, required: boolean): string {
  if (offered === 0) return `No enabled ${type} models. Add one on the Models tab first.`;
  return required
    ? 'Required: it replaces the current default model, together with the default provider.'
    : 'Written with the default provider; leave empty to choose it later.';
}

interface DefaultModelFieldsProps extends FieldsProps {
  models: LlmModelView[];
  modelRequired: boolean;
}

/** Makes the new provider the default one, with the model its reviews use. */
export function DefaultModelFields({ fields, models, modelRequired, onPatch }: DefaultModelFieldsProps) {
  const typeModels = vendorModelOptions(models, fields.type);
  return (
    <>
      <label className="field-check">
        <input type="checkbox" checked={fields.isDefault} onChange={e => onPatch({ isDefault: e.target.checked })} />
        <span>Use as the default provider</span>
      </label>
      {fields.isDefault && (
        <>
          <SettingField label="Default review model" scope="provider"
            hint="The model a review uses when its repository names no provider.">
            <Select ariaLabel="Default review model" value={fields.defaultModel}
              options={[{ value: '', label: '— select a model —' }, ...typeModels]}
              onChange={defaultModel => onPatch({ defaultModel })} />
          </SettingField>
          <small className="field-hint">{modelHint(typeModels.length, fields.type, modelRequired)}</small>
        </>
      )}
    </>
  );
}

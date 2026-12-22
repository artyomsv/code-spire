import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import {
  deleteLlmProvider, fetchLlmModels, fetchLlmProviders, llmProvidersKey, type LlmModelView, type LlmProviderView,
} from '../../api';
import { useEditDeepLink } from '../../hooks/useEditDeepLink';
import ConfirmDialog from '../ConfirmDialog';
import LlmMakeDefaultDialog from '../LlmMakeDefaultDialog';
import { preparationKeys } from '../work-items/workQueries';
import {
  failureText, invalidateLlmSettings, providerKeysKey, type KeyView,
} from './aiProvidersApi';
import ProviderCard, { type ProviderCardActions } from './ProviderCard';
import ProviderForm from './ProviderForm';

/** One array each while nothing is read, so the deep link's effect does not re-run on every render. */
const NO_PROVIDERS: LlmProviderView[] = [];
const NO_MODELS: LlmModelView[] = [];

/** The key an operator adds (`initial` null) or edits, and the provider it belongs to. */
interface KeyTarget {
  providerId: string;
  initial: KeyView | null;
}

/** The keys that were tested at a provider's old address, until a check at the new one answers. */
function useKeysToCheck() {
  const client = useQueryClient();
  const [byProvider, setByProvider] = useState<Record<string, string[]>>({});
  return {
    of: (providerId: string): readonly string[] => byProvider[providerId] ?? [],
    addressChanged(providerId: string) {
      const keys = client.getQueryData<KeyView[]>(providerKeysKey(providerId)) ?? [];
      setByProvider(previous => ({ ...previous, [providerId]: keys.map(key => key.id) }));
    },
    checked(providerId: string, keyId: string) {
      setByProvider(previous => ({
        ...previous, [providerId]: (previous[providerId] ?? []).filter(id => id !== keyId),
      }));
    },
  };
}

/** The providers, one card each with its keys, and the panels that change them. */
export default function ProvidersTab() {
  const client = useQueryClient();
  const providersRead = useQuery({ queryKey: llmProvidersKey, queryFn: () => fetchLlmProviders() });
  const modelsRead = useQuery({ queryKey: preparationKeys.llmModels(), queryFn: () => fetchLlmModels() });
  const providers = providersRead.data ?? NO_PROVIDERS;
  const models = modelsRead.data ?? NO_MODELS;
  const error = providersRead.error ?? modelsRead.error;
  // A cached list is shown at once but may be out of date: a provider is edited or deleted only once this visit's
  // reads answered, so a save cannot send back a value someone else changed.
  const current = providersRead.isFetchedAfterMount && providersRead.isSuccess
    && modelsRead.isFetchedAfterMount && modelsRead.isSuccess;
  const [form, setForm] = useState<'new' | LlmProviderView | null>(null);
  const [deleting, setDeleting] = useState<LlmProviderView | null>(null);
  const [defaultFor, setDefaultFor] = useState<LlmProviderView | null>(null);
  // The key panel mounts from this value.
  const [, setKeyTarget] = useState<KeyTarget | null>(null);
  const keysToCheck = useKeysToCheck();
  // An attention row names one provider; land the operator on it, not just on this page.
  useEditDeepLink(current ? providers : NO_PROVIDERS, setForm);

  const actions: ProviderCardActions = {
    onEdit: setForm,
    onDelete: setDeleting,
    onSetDefault: setDefaultFor,
    onAddKey: provider => setKeyTarget({ providerId: provider.id, initial: null }),
    onEditKey: (provider, key) => setKeyTarget({ providerId: provider.id, initial: key }),
    onKeyChecked: (provider, keyId) => keysToCheck.checked(provider.id, keyId),
  };

  async function providerSaved(saved: LlmProviderView) {
    if (form !== null && form !== 'new' && form.baseUrl !== saved.baseUrl) keysToCheck.addressChanged(saved.id);
    setForm(null);
    await invalidateLlmSettings(client);
  }

  async function remove(provider: LlmProviderView) {
    try {
      await deleteLlmProvider(provider.id);
    } catch (failure) {
      throw new Error(failureText(failure));
    }
    await invalidateLlmSettings(client);
  }

  return (
    <>
      <div className="ai-head">
        <p>Reviews and factory runs share the keys of a provider.</p>
        <button className="btn" type="button" onClick={() => setForm('new')}>
          <Plus size={15} aria-hidden="true" /> Add provider
        </button>
      </div>
      {error && <p className="modal-msg modal-error" role="alert">{failureText(error)}</p>}
      {!current && !error && providers.length > 0 && (
        <p className="prov-note" role="status">Showing the last list read. Editing opens once the current one answers.</p>
      )}
      {providersRead.data === undefined && !providersRead.error && (
        <p className="prov-note" role="status" aria-busy="true">Loading the providers…</p>
      )}
      {providersRead.data?.length === 0 && (
        <div className="card"><p className="prov-note">No LLM providers yet. Add one so reviews have a model to run.</p></div>
      )}
      {providers.map(provider => (
        <ProviderCard key={provider.id} provider={provider} current={current} keysToCheck={keysToCheck.of(provider.id)}
          actions={actions} />
      ))}

      {form && (
        <ProviderForm initial={form === 'new' ? null : form} models={models}
          hasEnabledDefault={providers.some(p => p.isDefault && p.enabled)}
          onClose={() => setForm(null)} onSaved={providerSaved} />
      )}
      {deleting && (
        <ConfirmDialog title={`Delete “${deleting.name}”?`} danger confirmLabel="Delete" busyLabel="Deleting…"
          message="This cannot be undone. Its switched-off keys are deleted with it. Switch off every key first."
          onConfirm={() => remove(deleting)} onClose={() => setDeleting(null)} />
      )}
      {defaultFor && (
        <LlmMakeDefaultDialog provider={defaultFor} models={models} onClose={() => setDefaultFor(null)}
          onSaved={async () => {
            setDefaultFor(null);
            await invalidateLlmSettings(client);
          }} />
      )}
    </>
  );
}

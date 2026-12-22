import { useQuery } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import {
  fetchLlmModels, fetchLlmProviders, llmProvidersKey, type LlmModelView, type LlmProviderView,
} from '../../api';
import { useEditDeepLink } from '../../hooks/useEditDeepLink';
import { preparationKeys } from '../work-items/workQueries';
import { failureText } from './aiProvidersApi';
import ProviderCard, { type ProviderCardActions } from './ProviderCard';
import ProviderDialogs, { useProviderDialogs, type OpenDialogs } from './ProviderDialogs';
import type { AddressChanges } from './useAddressChanges';

/** One array each while nothing is read, so the deep link's effect does not re-run on every render. */
const NO_PROVIDERS: LlmProviderView[] = [];
const NO_MODELS: LlmModelView[] = [];

function useProviderReads() {
  const providersRead = useQuery({ queryKey: llmProvidersKey, queryFn: () => fetchLlmProviders() });
  const modelsRead = useQuery({ queryKey: preparationKeys.llmModels(), queryFn: () => fetchLlmModels() });
  return {
    providers: providersRead.data ?? NO_PROVIDERS,
    models: modelsRead.data ?? NO_MODELS,
    error: providersRead.error ?? modelsRead.error,
    loading: providersRead.data === undefined && !providersRead.error,
    empty: providersRead.data?.length === 0,
    // A cached list is shown at once but may be out of date: a provider is edited or deleted only once this visit's
    // reads answered, so a save cannot send back a value someone else changed.
    current: providersRead.isFetchedAfterMount && providersRead.isSuccess
      && modelsRead.isFetchedAfterMount && modelsRead.isSuccess,
  };
}

/** What there is to say about the list itself: it failed, is old, is not read yet, or has no provider. */
function ListStatus({ reads }: { reads: ReturnType<typeof useProviderReads> }) {
  const { providers, error, loading, empty, current } = reads;
  return (
    <>
      {error && <p className="modal-msg modal-error" role="alert">{failureText(error)}</p>}
      {!current && !error && providers.length > 0 && (
        <p className="prov-note" role="status">Showing the last list read. Editing opens once the current one answers.</p>
      )}
      {loading && <p className="prov-note" role="status" aria-busy="true">Loading the providers…</p>}
      {empty && (
        <div className="card"><p className="prov-note">No LLM providers yet. Add one so reviews have a model to run.</p></div>
      )}
    </>
  );
}

function cardActions(dialogs: OpenDialogs, addressChanges: AddressChanges): ProviderCardActions {
  return {
    onEdit: dialogs.setForm,
    onDelete: dialogs.setDeleting,
    onSetDefault: dialogs.setDefaultFor,
    onAddKey: provider => dialogs.setKeyTarget({ providerId: provider.id, initial: null }),
    onEditKey: (provider, key) => dialogs.setKeyTarget({ providerId: provider.id, initial: key }),
    onKeyPassed: (provider, keyId) => addressChanges.keyPassed(provider.id, keyId),
  };
}

/** The providers, one card each with its keys, and the panels that change them. */
export default function ProvidersTab({ addressChanges }: { addressChanges: AddressChanges }) {
  const reads = useProviderReads();
  const { providers, models, current } = reads;
  const dialogs = useProviderDialogs();
  // A link with ?edit=<id>, as an old bookmark or attention row has, opens that provider's form.
  useEditDeepLink(current ? providers : NO_PROVIDERS, dialogs.setForm);
  const actions = cardActions(dialogs, addressChanges);
  return (
    <>
      <div className="ai-head">
        <p>Reviews and factory runs share the keys of a provider.</p>
        <button className="btn" type="button" onClick={() => dialogs.setForm('new')}>
          <Plus size={15} aria-hidden="true" /> Add provider
        </button>
      </div>
      <ListStatus reads={reads} />
      {providers.map(provider => (
        <ProviderCard key={provider.id} provider={provider} current={current}
          passedAtNewAddress={addressChanges.passedAtNewAddress(provider.id)} actions={actions} />
      ))}
      <ProviderDialogs open={dialogs} providers={providers} models={models} addressChanges={addressChanges} />
    </>
  );
}

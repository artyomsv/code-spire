import { useQuery } from '@tanstack/react-query';
import type { LlmProviderView } from '../../api';
import { fetchProviderKeys, providerKeysKey, type KeyView } from './aiProvidersApi';
import ProviderKeysTable from './ProviderKeysTable';
import ReadError from './ReadError';

/** What a card asks its page for; the page owns the panels these open. */
export interface ProviderCardActions {
  onEdit: (provider: LlmProviderView) => void;
  onDelete: (provider: LlmProviderView) => void;
  onSetDefault: (provider: LlmProviderView) => void;
  onAddKey: (provider: LlmProviderView) => void;
  onEditKey: (provider: LlmProviderView, key: KeyView) => void;
}

interface ProviderCardProps {
  provider: LlmProviderView;
  /** This visit's read of the providers answered, so the provider and its keys may be edited or deleted. */
  current: boolean;
  actions: ProviderCardActions;
}

function CardHead({ provider, current, actions }: ProviderCardProps) {
  const { name } = provider;
  return (
    <div className="prov-head ai-card-head">
      <div>
        <div className="ai-card-name">
          <h2 className="prov-title">{name}</h2>
          {provider.isDefault && <span className="chip on">Default for reviews</span>}
          {!provider.enabled && <span className="chip warn">Provider is off</span>}
        </div>
        <div className="prov-sub ai-address">{provider.type} · {provider.baseUrl}</div>
      </div>
      <div className="prov-actions">
        {!provider.isDefault && (
          <button className="btn-ghost sm" type="button" disabled={!current} aria-label={`Set default: ${name}`}
            onClick={() => actions.onSetDefault(provider)}>Set default</button>
        )}
        <button className="btn-ghost sm" type="button" disabled={!current} aria-label={`Edit provider ${name}`}
          onClick={() => actions.onEdit(provider)}>Edit provider</button>
        <button className="btn-ghost sm danger" type="button" disabled={!current} aria-label={`Delete provider ${name}`}
          onClick={() => actions.onDelete(provider)}>Delete provider</button>
        <button className="btn-ghost sm" type="button" disabled={!current} aria-label={`Add key to ${name}`}
          onClick={() => actions.onAddKey(provider)}>Add key</button>
      </div>
    </div>
  );
}

/** One provider with its keys. A failed read of the keys says so: it never looks like a provider that spent nothing. */
export default function ProviderCard({ provider, current, actions }: ProviderCardProps) {
  const read = useQuery({ queryKey: providerKeysKey(provider.id), queryFn: () => fetchProviderKeys(provider.id) });
  const keys = read.data;
  return (
    <section className="card" aria-label={provider.name}>
      <CardHead provider={provider} current={current} actions={actions} />
      {read.error && (
        <ReadError what="the keys" retryOf={`the keys of ${provider.name}`} error={read.error}
          onRetry={() => void read.refetch()} />
      )}
      {keys === undefined && !read.error && <p className="prov-note" role="status" aria-busy="true">Loading the keys…</p>}
      {keys !== undefined && (
        // A replacement key goes to the address of the provider, so the address shown must be this visit's too.
        <ProviderKeysTable provider={provider} keys={keys}
          current={current && read.isFetchedAfterMount && read.isSuccess}
          onEdit={key => actions.onEditKey(provider, key)} />
      )}
    </section>
  );
}

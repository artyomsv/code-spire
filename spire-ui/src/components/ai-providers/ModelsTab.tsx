import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import {
  deleteLlmModel, fetchLlmCatalog, fetchLlmModels, fetchLlmProviders, llmCatalogKey, llmProvidersKey,
  type CatalogModelView, type CatalogRowView, type LlmModelView, type LlmProviderView,
} from '../../api';
import { useModelTab } from '../../hooks/useModelTab';
import { catalogAsModel, catalogNames } from '../../llmCatalog';
import ConfirmDialog from '../ConfirmDialog';
import SettingsLlmCatalogHeader from '../SettingsLlmCatalogHeader';
import SettingsLlmDefaultModel from '../SettingsLlmDefaultModel';
import SettingsLlmModelForm from '../SettingsLlmModelForm';
import { type ModelRowActions } from '../SettingsLlmModelsTable';
import SettingsLlmModelTabs from '../SettingsLlmModelTabs';
import Tooltip from '../Tooltip';
import { preparationKeys } from '../work-items/workQueries';
import { failureText, invalidateLlmSettings } from './aiProvidersApi';

const NO_PROVIDERS: LlmProviderView[] = [];
const NO_MODELS: LlmModelView[] = [];
const NO_ROWS: CatalogRowView[] = [];

/** A manual model's delete, waiting for its confirmation; "Use catalog" deletes the one that shadows a catalog entry. */
interface ConfirmDelete {
  model: LlmModelView;
  useCatalog: boolean;
}

function DeleteModelDialog({ confirm, onClose }: { confirm: ConfirmDelete; onClose: () => void }) {
  const client = useQueryClient();
  const { model, useCatalog } = confirm;
  return (
    <ConfirmDialog danger title={useCatalog ? `Use the catalog for “${model.name}”?` : `Delete “${model.label}”?`}
      message={useCatalog
        ? 'This deletes the manual model. The catalog model with the same name takes its place, unless another manual model answers to one of its names; while it is in use that case is refused.'
        : 'This cannot be undone.'}
      confirmLabel={useCatalog ? 'Use catalog' : 'Delete'} onClose={onClose}
      onConfirm={async () => {
        await deleteLlmModel(model.id as string);
        await invalidateLlmSettings(client);
      }} />
  );
}

/** The default review model, then the models by vendor: manual ones and the catalog's. */
export default function ModelsTab() {
  const client = useQueryClient();
  const providersRead = useQuery({ queryKey: llmProvidersKey, queryFn: () => fetchLlmProviders() });
  // Shared with the preparation form and the build step: a model saved here reaches their model lists.
  const modelsRead = useQuery({ queryKey: preparationKeys.llmModels(), queryFn: () => fetchLlmModels() });
  const catalogRead = useQuery({ queryKey: llmCatalogKey, queryFn: () => fetchLlmCatalog() });
  const providers = providersRead.data ?? NO_PROVIDERS;
  const models = modelsRead.data ?? NO_MODELS;
  const catalogRows = catalogRead.data?.rows ?? NO_ROWS;
  const modelsLoading = modelsRead.data === undefined && !modelsRead.error;
  const error = providersRead.error ?? modelsRead.error;
  // A cached list is shown at once but may be out of date: a row is edited or deleted only once this visit's reads
  // answered, so a save cannot send back a value someone else changed.
  const current = providersRead.isFetchedAfterMount && providersRead.isSuccess
    && modelsRead.isFetchedAfterMount && modelsRead.isSuccess;
  const [modelForm, setModelForm] = useState<'new' | LlmModelView | null>(null);
  const [confirmDelete, setConfirmDelete] = useState<ConfirmDelete | null>(null);
  const [catalogDetail, setCatalogDetail] = useState<CatalogModelView | null>(null);
  const modelTab = useModelTab(providers);
  const modelActions: ModelRowActions = {
    current,
    onEdit: setModelForm,
    onDelete: model => setConfirmDelete({ model, useCatalog: false }),
    onUseCatalog: model => setConfirmDelete({ model, useCatalog: true }),
    onOpenCatalog: setCatalogDetail,
  };

  return (
    <>
      {error && <p className="modal-msg modal-error" role="alert">{failureText(error)}</p>}

      <SettingsLlmDefaultModel providers={providers} models={models} />

      <div className="card">
        <div className="head">
          <h3>Models</h3>
          <span className="k">catalog · pricing</span>
          <Tooltip label="Add model" className="tt-push">
            <button className="iconbtn" onClick={() => setModelForm('new')} aria-label="Add model">
              <Plus size={15} />
            </button>
          </Tooltip>
        </div>
        <SettingsLlmCatalogHeader catalog={catalogRead.data}
          failure={catalogRead.error ? failureText(catalogRead.error) : null} onRetry={() => void catalogRead.refetch()} />
        {modelsLoading ? (
          <p className="prov-note" role="status" aria-busy="true">Loading the models…</p>
        ) : (
          <SettingsLlmModelTabs tabs={modelTab.tabs} tab={modelTab.tab} onTab={modelTab.select} models={models}
            catalogRows={catalogRows} actions={modelActions} keysRead={modelTab.keysRead} />
        )}
      </div>

      {modelForm && (
        <SettingsLlmModelForm
          initial={modelForm === 'new' ? null : modelForm}
          defaultType={modelTab.tab?.type}
          catalogNames={catalogNames(catalogRows)}
          onClose={() => setModelForm(null)}
          onSaved={async () => {
            setModelForm(null);
            await invalidateLlmSettings(client);
          }}
        />
      )}
      {confirmDelete && <DeleteModelDialog confirm={confirmDelete} onClose={() => setConfirmDelete(null)} />}
      {catalogDetail && (
        <SettingsLlmModelForm initial={catalogAsModel(catalogDetail)} catalog={catalogDetail}
          onClose={() => setCatalogDetail(null)} onSaved={async () => setCatalogDetail(null)} />
      )}
    </>
  );
}

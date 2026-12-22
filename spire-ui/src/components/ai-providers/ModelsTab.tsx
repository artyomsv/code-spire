import { useQuery } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import {
  fetchLlmCatalog, fetchLlmModels, fetchLlmProviders, llmCatalogKey, llmProvidersKey,
  type CatalogRowView, type LlmModelView, type LlmProviderView,
} from '../../api';
import { useModelTab } from '../../hooks/useModelTab';
import SettingsLlmCatalogHeader from '../SettingsLlmCatalogHeader';
import SettingsLlmDefaultModel from '../SettingsLlmDefaultModel';
import { type ModelRowActions } from '../SettingsLlmModelsTable';
import SettingsLlmModelTabs from '../SettingsLlmModelTabs';
import Tooltip from '../Tooltip';
import { preparationKeys } from '../work-items/workQueries';
import { failureText } from './aiProvidersApi';
import ModelDialogs, { useModelDialogs } from './ModelDialogs';

const NO_PROVIDERS: LlmProviderView[] = [];
const NO_MODELS: LlmModelView[] = [];
const NO_ROWS: CatalogRowView[] = [];

function useModelReads() {
  const providersRead = useQuery({ queryKey: llmProvidersKey, queryFn: () => fetchLlmProviders() });
  // Shared with the preparation form and the build step: a model saved here reaches their model lists.
  const modelsRead = useQuery({ queryKey: preparationKeys.llmModels(), queryFn: () => fetchLlmModels() });
  const catalogRead = useQuery({ queryKey: llmCatalogKey, queryFn: () => fetchLlmCatalog() });
  return {
    providers: providersRead.data ?? NO_PROVIDERS,
    models: modelsRead.data ?? NO_MODELS,
    modelsLoading: modelsRead.data === undefined && !modelsRead.error,
    error: providersRead.error ?? modelsRead.error,
    catalog: catalogRead.data,
    catalogRows: catalogRead.data?.rows ?? NO_ROWS,
    catalogFailure: catalogRead.error ? failureText(catalogRead.error) : null,
    retryCatalog: () => void catalogRead.refetch(),
    // A cached list is shown at once but may be out of date: a row is edited or deleted only once this visit's reads
    // answered, so a save cannot send back a value someone else changed.
    current: providersRead.isFetchedAfterMount && providersRead.isSuccess
      && modelsRead.isFetchedAfterMount && modelsRead.isSuccess,
  };
}

interface ModelsCardProps {
  reads: ReturnType<typeof useModelReads>;
  modelTab: ReturnType<typeof useModelTab>;
  actions: ModelRowActions;
  onAdd: () => void;
}

function ModelsCard({ reads, modelTab, actions, onAdd }: ModelsCardProps) {
  return (
    <div className="card">
      <div className="head">
        <h3>Models</h3>
        <span className="k">catalog · pricing</span>
        <Tooltip label="Add model" className="tt-push">
          <button className="iconbtn" onClick={onAdd} aria-label="Add model">
            <Plus size={15} />
          </button>
        </Tooltip>
      </div>
      <SettingsLlmCatalogHeader catalog={reads.catalog} failure={reads.catalogFailure} onRetry={reads.retryCatalog} />
      {reads.modelsLoading ? (
        <p className="prov-note" role="status" aria-busy="true">Loading the models…</p>
      ) : (
        <SettingsLlmModelTabs tabs={modelTab.tabs} tab={modelTab.tab} onTab={modelTab.select} models={reads.models}
          catalogRows={reads.catalogRows} actions={actions} />
      )}
    </div>
  );
}

/** The default review model, then the models by vendor: manual ones and the catalog's. */
export default function ModelsTab() {
  const reads = useModelReads();
  const dialogs = useModelDialogs();
  const modelTab = useModelTab(reads.providers);
  const actions: ModelRowActions = {
    current: reads.current,
    onEdit: dialogs.setModelForm,
    onDelete: model => dialogs.setConfirmDelete({ model, useCatalog: false }),
    onUseCatalog: model => dialogs.setConfirmDelete({ model, useCatalog: true }),
    onOpenCatalog: dialogs.setCatalogDetail,
  };
  return (
    <>
      {reads.error && <p className="modal-msg modal-error" role="alert">{failureText(reads.error)}</p>}
      <SettingsLlmDefaultModel providers={reads.providers} models={reads.models} />
      <ModelsCard reads={reads} modelTab={modelTab} actions={actions} onAdd={() => dialogs.setModelForm('new')} />
      <ModelDialogs open={dialogs} defaultType={modelTab.tab?.type} catalogRows={reads.catalogRows} />
    </>
  );
}

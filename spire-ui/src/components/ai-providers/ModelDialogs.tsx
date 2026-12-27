import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import {
  deleteLlmModel, type CatalogModelView, type CatalogRowView, type LlmModelView, type LlmType,
} from '../../api';
import { catalogAsModel, catalogNames } from '../../llmCatalog';
import ConfirmDialog from '../ConfirmDialog';
import SettingsLlmModelForm from '../SettingsLlmModelForm';
import { invalidateLlmSettings } from './aiProvidersApi';

/** A manual model's delete, waiting for its confirmation; "Use catalog" deletes the one that shadows a catalog entry. */
interface ConfirmDelete {
  model: LlmModelView;
  useCatalog: boolean;
}

/** Which dialog of the models tab is open, and for what. */
export function useModelDialogs() {
  const [modelForm, setModelForm] = useState<'new' | LlmModelView | null>(null);
  const [confirmDelete, setConfirmDelete] = useState<ConfirmDelete | null>(null);
  const [catalogDetail, setCatalogDetail] = useState<CatalogModelView | null>(null);
  return { modelForm, setModelForm, confirmDelete, setConfirmDelete, catalogDetail, setCatalogDetail };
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

interface ModelDialogsProps {
  open: ReturnType<typeof useModelDialogs>;
  /** A new model's type: the vendor tab the list shows. */
  defaultType: LlmType | undefined;
  catalogRows: CatalogRowView[];
}

/** The open dialog of the models tab, if any. */
export default function ModelDialogs({ open, defaultType, catalogRows }: ModelDialogsProps) {
  const client = useQueryClient();
  const { modelForm, setModelForm, confirmDelete, setConfirmDelete, catalogDetail, setCatalogDetail } = open;
  return (
    <>
      {modelForm && (
        <SettingsLlmModelForm
          initial={modelForm === 'new' ? null : modelForm}
          defaultType={defaultType}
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

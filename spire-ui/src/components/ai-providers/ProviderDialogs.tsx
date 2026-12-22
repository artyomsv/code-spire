import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { deleteLlmProvider, type LlmModelView, type LlmProviderView } from '../../api';
import ConfirmDialog from '../ConfirmDialog';
import LlmMakeDefaultDialog from '../LlmMakeDefaultDialog';
import { failureText, invalidateLlmSettings, type KeyView } from './aiProvidersApi';
import KeyForm from './KeyForm';
import ProviderForm from './ProviderForm';
import type { AddressChanges } from './useAddressChanges';

/** The key an operator adds (`initial` null) or edits, and the provider it belongs to, as shown at that moment. */
interface KeyTarget {
  provider: LlmProviderView;
  initial: KeyView | null;
}

/** Which panel or dialog of the keys tab is open, and for what. */
export function useProviderDialogs() {
  const [form, setForm] = useState<'new' | LlmProviderView | null>(null);
  const [deleting, setDeleting] = useState<LlmProviderView | null>(null);
  const [defaultFor, setDefaultFor] = useState<LlmProviderView | null>(null);
  const [keyTarget, setKeyTarget] = useState<KeyTarget | null>(null);
  return { form, setForm, deleting, setDeleting, defaultFor, setDefaultFor, keyTarget, setKeyTarget };
}

export type OpenDialogs = ReturnType<typeof useProviderDialogs>;

interface ProviderPanelProps {
  target: 'new' | LlmProviderView;
  providers: LlmProviderView[];
  models: LlmModelView[];
  addressChanges: AddressChanges;
  onClose: () => void;
}

function ProviderPanel({ target, providers, models, addressChanges, onClose }: ProviderPanelProps) {
  const client = useQueryClient();

  async function providerSaved(saved: LlmProviderView) {
    if (target !== 'new' && target.baseUrl !== saved.baseUrl) addressChanges.addressChanged(saved.id);
    onClose();
    await invalidateLlmSettings(client);
  }

  return (
    <ProviderForm initial={target === 'new' ? null : target} models={models}
      hasEnabledDefault={providers.some(p => p.isDefault && p.enabled)} onClose={onClose} onSaved={providerSaved} />
  );
}

interface KeyPanelProps {
  target: KeyTarget;
  addressChanges: AddressChanges;
  onClose: () => void;
}

function KeyPanel({ target, addressChanges, onClose }: KeyPanelProps) {
  /** A saved secret was tested at the current address, so the "old address" hint no longer names that key. */
  function keySaved(saved: KeyView, tested: boolean) {
    if (tested) addressChanges.keyPassed(target.provider.id, saved.id);
    onClose();
  }

  return <KeyForm provider={target.provider} initial={target.initial} onClose={onClose} onSaved={keySaved} />;
}

function DeleteProviderDialog({ provider, onClose }: { provider: LlmProviderView; onClose: () => void }) {
  const client = useQueryClient();

  async function remove() {
    try {
      await deleteLlmProvider(provider.id);
    } catch (failure) {
      throw new Error(failureText(failure));
    }
    await invalidateLlmSettings(client);
  }

  return (
    <ConfirmDialog title={`Delete “${provider.name}”?`} danger confirmLabel="Delete" busyLabel="Deleting…"
      message="This cannot be undone. Its switched-off keys are deleted with it. Switch off every key first."
      onConfirm={remove} onClose={onClose} />
  );
}

interface ProviderDialogsProps {
  open: OpenDialogs;
  providers: LlmProviderView[];
  models: LlmModelView[];
  addressChanges: AddressChanges;
}

/** The open panel or dialog of the keys tab, if any. */
export default function ProviderDialogs({ open, providers, models, addressChanges }: ProviderDialogsProps) {
  const client = useQueryClient();
  const { form, setForm, deleting, setDeleting, defaultFor, setDefaultFor, keyTarget, setKeyTarget } = open;
  return (
    <>
      {form && (
        // Keyed, as the key panel is: a form kept for another provider would save this one's name and address to it.
        <ProviderPanel key={form === 'new' ? 'new' : form.id} target={form} providers={providers} models={models}
          addressChanges={addressChanges} onClose={() => setForm(null)} />
      )}
      {keyTarget && (
        // Keyed: the panel does not trap focus, so another row's Edit can be pressed behind it. A form kept for that
        // row would save what was typed for the first key to the second.
        <KeyPanel key={`${keyTarget.provider.id}/${keyTarget.initial?.id ?? 'new'}`} target={keyTarget}
          addressChanges={addressChanges} onClose={() => setKeyTarget(null)} />
      )}
      {deleting && <DeleteProviderDialog provider={deleting} onClose={() => setDeleting(null)} />}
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

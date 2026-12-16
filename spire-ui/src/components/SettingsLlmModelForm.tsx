import { useState } from 'react';
import { createLlmModel, updateLlmModel, type CatalogModelView, type LlmModelInput, type LlmModelView, type LlmType } from '../api';
import CatalogModelDetails from './CatalogModelDetails';
import type { RateType } from '../llmPricing';
import Select from './Select';
import SettingsLlmModelDialectFields, { type ApiDialect } from './SettingsLlmModelDialectFields';
import ModelRateFields, {
  initialNotBilled,
  initialRates,
  notBilledPayload,
  ratesPayload,
  validateRates,
  type EditablePricingMode,
} from './SettingsLlmModelRateFields';

// Phase 1: OpenAI only. Anthropic/Gemini land in phase 2. Duplicated from SettingsLlmProviders
// (which owns the provider form's identical Type select) rather than shared, to keep this file
// self-contained after the extraction — both lists are a single line and change together anyway.
const LLM_TYPES: LlmType[] = ['openai', 'anthropic', 'gemini'];

/** The three identity fields grouped into one state slot to stay under the 8-`useState` limit —
 *  they always change together (one form, one submit) and nothing here needs its own effect. */
interface ModelIdentity {
  type: LlmType;
  name: string;
  label: string;
}

interface SettingsLlmModelFormProps {
  initial: LlmModelView | null;
  /** Every name the model catalog answers to; a manual model with one of them overrides that catalog entry. */
  catalogNames?: Set<string>;
  /** A catalog model, shown read-only: {@code initial} is its form shape (catalogAsModel), this its own details. */
  catalog?: CatalogModelView;
  /** A new model's type: the vendor tab the list shows. */
  defaultType?: LlmType;
  onClose: () => void;
  onSaved: () => Promise<void>;
}

export default function SettingsLlmModelForm({ initial, catalogNames, catalog, defaultType, onClose, onSaved }: SettingsLlmModelFormProps) {
  const editing = initial !== null;
  const title = catalog ? catalog.displayName || 'Catalog model' : editing ? 'Edit model' : 'Add model';
  const [identity, setIdentity] = useState<ModelIdentity>({
    type: initial?.type ?? defaultType ?? 'openai',
    name: initial?.name ?? '',
    label: initial?.label ?? '',
  });
  const [pricingMode, setPricingMode] = useState<EditablePricingMode>(initial?.pricingMode ?? 'METERED');
  const [rates, setRates] = useState<Record<RateType, string>>(() => initialRates(initial));
  const [notBilled, setNotBilled] = useState<Record<RateType, boolean>>(() => initialNotBilled(initial));
  /**
   * Ticking the box CLEARS that type's rate. The input goes blank and disabled either way, so leaving
   * the number in state made the save refuse a value nobody could see or edit — the operator had to
   * untick, clear it by hand and tick again.
   */
  function assert(type: RateType, value: boolean) {
    setNotBilled(current => ({ ...current, [type]: value }));
    if (value) setRate(type, '');
  }
  const [dialect, setDialect] = useState<ApiDialect>({
    outputTokenParam: initial?.outputTokenParam ?? 'MAX_TOKENS',
    supportsTemperature: initial?.supportsTemperature ?? true,
    reasoningEffort: initial?.reasoningEffort ?? '',
  });
  const [extraParams, setExtraParams] = useState(
    initial && initial.extraParams && Object.keys(initial.extraParams).length > 0
      ? JSON.stringify(initial.extraParams, null, 2)
      : '',
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  function updateIdentity(patch: Partial<ModelIdentity>) {
    setIdentity((prev) => ({ ...prev, ...patch }));
  }

  function updateDialect(patch: Partial<ApiDialect>) {
    setDialect((prev) => ({ ...prev, ...patch }));
  }

  function setRate(type: RateType, value: string) {
    setRates((prev) => ({ ...prev, [type]: value }));
  }

  function parseExtraParams(): Record<string, unknown> | null {
    if (!extraParams.trim()) return {};
    let value: unknown;
    try {
      value = JSON.parse(extraParams);
    } catch {
      setError('Extra params must be valid JSON.');
      return null;
    }
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      setError('Extra params must be a JSON object, e.g. {"service_tier": "flex"}.');
      return null;
    }
    return value as Record<string, unknown>;
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    const rateError = validateRates(pricingMode, rates, notBilled);
    if (rateError) {
      setError(rateError);
      return;
    }
    const parsedExtra = parseExtraParams();
    if (parsedExtra === null) return;
    setBusy(true);
    setError(null);
    const input: LlmModelInput = {
      type: identity.type,
      name: identity.name.trim(),
      label: identity.label.trim() || identity.name.trim(),
      pricingMode,
      rates: ratesPayload(pricingMode, rates),
      notBilled: notBilledPayload(pricingMode, notBilled),
      outputTokenParam: dialect.outputTokenParam,
      supportsTemperature: dialect.supportsTemperature,
      reasoningEffort: dialect.reasoningEffort.trim() || null,
      extraParams: parsedExtra,
      enabled: initial?.enabled ?? true,
    };
    try {
      if (editing && initial?.id) {
        await updateLlmModel(initial.id, input);
      } else {
        await createLlmModel(input);
      }
      await onSaved();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="modal-overlay">
      <div className="modal tall model-dialog" onClick={(e) => e.stopPropagation()} role="dialog" aria-modal="true" aria-label={title}>
        <h3>{title}</h3>
        {catalog && <p className="prov-sub" role="note">This model comes from the model catalog and changes only through a catalog update.</p>}
        <form className="modal-body" onSubmit={submit}>
          <fieldset className="model-readonly" disabled={catalog !== undefined}>
          <div className="model-panes">
            <div className="model-pane">
              <div className="field-row-2">
                <label className="field">
                  <span>Type</span>
                  <Select
                    ariaLabel="Type"
                    value={identity.type}
                    options={LLM_TYPES.map((t) => ({ value: t, label: t }))}
                    onChange={(v) => updateIdentity({ type: v as LlmType })}
                  />
                </label>
                <label className="field">
                  <span>Model name</span>
                  <input
                    className="mono"
                    placeholder={catalog ? undefined : 'gpt-4o'}
                    value={identity.name}
                    onChange={(e) => updateIdentity({ name: e.target.value })}
                  />
                </label>
              </div>
              {catalogNames?.has(identity.name.trim()) && (
                <small className="field-hint" role="note">This overrides the catalog model with the same name.</small>
              )}

              <label className="field">
                <span>
                  Label <span className="field-optional">defaults to the model name</span>
                </span>
                <input placeholder={catalog ? undefined : 'GPT-4o'} value={identity.label} onChange={(e) => updateIdentity({ label: e.target.value })} />
              </label>

              <label className="field-check">
                <input
                  type="checkbox"
                  checked={pricingMode === 'UNMETERED'}
                  onChange={(e) => setPricingMode(e.target.checked ? 'UNMETERED' : 'METERED')}
                />
                <span>Self-hosted — no per-token cost (UNMETERED)</span>
              </label>

              <SettingsLlmModelDialectFields
                type={identity.type}
                dialect={dialect}
                onDialectChange={updateDialect}
                extraParams={extraParams}
                onExtraParamsChange={setExtraParams}
                readOnly={catalog !== undefined}
              />
            </div>

            <section className="model-prices" aria-label="Prices">
              <div className="model-prices-title">Prices · $ per 1M tokens</div>
              {pricingMode === 'METERED'
                ? <ModelRateFields rates={rates} onChange={setRate} notBilled={notBilled} onNotBilled={assert}
                  readOnly={catalog !== undefined} />
                : <small className="field-hint">Self-hosted: this model has no per-token price.</small>}
            </section>
          </div>
          </fieldset>
          {catalog && <CatalogModelDetails model={catalog} />}

          {error && <div className="modal-msg modal-error">{error}</div>}

          <div className="modal-actions">
            <button type="button" className="btn-ghost" onClick={onClose}>
              {catalog ? 'Close' : 'Cancel'}
            </button>
            {!catalog && <button type="submit" className="btn" disabled={busy}>
              {busy ? 'Saving…' : editing ? 'Save changes' : 'Add model'}
            </button>}
          </div>
        </form>
      </div>
    </div>
  );
}

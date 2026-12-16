import { useId } from 'react';
import type { LlmModelView, PricingMode } from '../api';
import { dollarsToMillicentsPerMillion, millicentsPerMillionToDollars } from '../money';
import { MANDATORY_RATE_TYPES, RATE_TYPES, TOKEN_TYPE_LABEL, type RateType } from '../llmPricing';

export type EditablePricingMode = Exclude<PricingMode, 'UNKNOWN'>;

/** A rate field's placeholder — a plausible order of magnitude for that dimension, never a real
 *  vendor's actual current price (prices drift; see ADR-018 on why this is operator-entered). */
const RATE_PLACEHOLDER: Record<RateType, string> = {
  INPUT: '2.50',
  CACHED_INPUT: '0.30',
  CACHE_WRITE: '3.75',
  OUTPUT: '10.00',
  REASONING: '10.00',
};

/** Which types the operator has asserted the vendor does not bill. Any type may carry one. */
export function initialNotBilled(initial: LlmModelView | null): Record<RateType, boolean> {
  const out = {} as Record<RateType, boolean>;
  for (const type of RATE_TYPES) out[type] = !!initial?.notBilled?.includes(type);
  return out;
}

/** The assertion as the API takes it: only the optional types can carry one. */
export function notBilledPayload(mode: EditablePricingMode, notBilled: Record<RateType, boolean>): RateType[] {
  if (mode === 'UNMETERED') return [];
  return RATE_TYPES.filter(type => notBilled[type]);
}

/** Blank when absent, so a never-filled field round-trips as blank rather than as "$0". */
export function initialRates(initial: LlmModelView | null): Record<RateType, string> {
  const out = {} as Record<RateType, string>;
  for (const type of RATE_TYPES) {
    const mc = initial?.rates[type];
    out[type] = mc != null ? String(millicentsPerMillionToDollars(mc)) : '';
  }
  return out;
}

/**
 * Validates the rate fields for the pricing mode chosen. A blank mandatory field or a non-positive
 * rate is an error, not a default — `Number('') || 0` is exactly the bug this form exists to remove.
 * Returns the first violation found, or null when the fields are saveable.
 */
export function validateRates(mode: EditablePricingMode, rates: Record<RateType, string>,
                              notBilled: Record<RateType, boolean> = {} as Record<RateType, boolean>): string | null {
  if (mode === 'UNMETERED') return null;
  for (const type of RATE_TYPES) {
    const raw = rates[type].trim();
    const mandatory = MANDATORY_RATE_TYPES.includes(type);
    if (notBilled[type]) {
      if (raw !== '') return `${TOKEN_TYPE_LABEL[type]} has both a rate and "not billed". Keep the one that is true.`;
      continue; // an assertion counts as said, for any type: some vendors bill nothing for one of them
    }
    if (raw === '') {
      if (mandatory) return `${TOKEN_TYPE_LABEL[type]} needs a rate, or the mark saying this vendor does not bill it.`;
      continue; // left blank: nobody has said what it costs, so a call reporting it stays unpriced
    }
    if (!(Number(raw) > 0)) return `${TOKEN_TYPE_LABEL[type]} rate must be greater than zero.`;
  }
  return null;
}

/** Only the filled-in fields become rates — a blank one is an ABSENT rate, never a zero one. */
export function ratesPayload(
  mode: EditablePricingMode,
  rates: Record<RateType, string>,
): Partial<Record<RateType, number>> {
  if (mode === 'UNMETERED') return {};
  const out: Partial<Record<RateType, number>> = {};
  for (const type of RATE_TYPES) {
    const raw = rates[type].trim();
    if (raw === '') continue;
    out[type] = dollarsToMillicentsPerMillion(Number(raw));
  }
  return out;
}

interface RateFieldProps {
  type: RateType;
  value: string;
  onChange: (value: string) => void;
  notBilled: boolean;
  onNotBilled: (value: boolean) => void;
  /** A catalog model: the field says what the catalog states, never an example price. */
  readOnly: boolean;
}

/**
 * What a rate field shows. Editable: the typed value, blank when not billed. Read-only: the price, or in words why
 * there is none; an example placeholder there would read as the catalog's own price.
 */
function shownRate(value: string, notBilled: boolean, readOnly: boolean): string {
  if (readOnly && value === '') return notBilled ? 'not billed' : 'not priced';
  return notBilled ? '' : value;
}

/** One rate input, mapped over {@link RATE_TYPES} rather than hand-written per dimension — the label,
 *  the optional/mandatory marker and the placeholder all already come from shared, tested tables. The
 *  row shows only the type's name and a star when it is required; the input's own name still says the
 *  whole thing ("Input rate $ / 1M tokens, required"), which a screen reader and the tests both read. */
function RateField({ type, value, onChange, notBilled, onNotBilled, readOnly }: RateFieldProps) {
  const id = useId();
  const mandatory = MANDATORY_RATE_TYPES.includes(type);
  return (
    <div className="price-item">
      <label className="price-name" htmlFor={id}>
        {TOKEN_TYPE_LABEL[type]}
        {mandatory && <span className="price-required" aria-hidden="true"> *</span>}
      </label>
      <input
        id={id}
        className="mono price-input"
        aria-label={`${TOKEN_TYPE_LABEL[type]} rate $ / 1M tokens, ${mandatory ? 'required' : 'optional'}`}
        inputMode="decimal"
        placeholder={readOnly ? undefined : RATE_PLACEHOLDER[type]}
        value={shownRate(value, notBilled, readOnly)}
        disabled={notBilled || readOnly}
        onChange={(e) => onChange(e.target.value)}
      />
      <NotBilledBox type={type} checked={notBilled} onChange={onNotBilled} />
    </div>
  );
}

/**
 * An assertion, not a zero: the operator says this vendor charges nothing for this type. A run that reports a type
 * with neither a rate nor this box stops the item with an unknown cost.
 */
function NotBilledBox({ type, checked, onChange }: { type: RateType; checked: boolean; onChange: (value: boolean) => void }) {
  return (
    <label className="field-check">
      <input
        type="checkbox"
        aria-label={`${TOKEN_TYPE_LABEL[type]}: the vendor does not bill this`}
        checked={checked}
        onChange={(e) => onChange(e.target.checked)}
      />
      <span>The vendor does not bill this</span>
    </label>
  );
}

interface ModelRateFieldsProps {
  rates: Record<RateType, string>;
  onChange: (type: RateType, value: string) => void;
  notBilled: Record<RateType, boolean>;
  onNotBilled: (type: RateType, value: boolean) => void;
  /** A catalog model, shown read-only. */
  readOnly?: boolean;
}

/** The model form's rate row — shown only under METERED (the parent hides this entirely when the
 *  model is marked self-hosted, rather than rendering disabled inputs nobody can fill in anyway). */
export default function ModelRateFields({ rates, onChange, notBilled, onNotBilled, readOnly = false }: ModelRateFieldsProps) {
  return (
    <>
      <div className="price-list">
        {RATE_TYPES.map((type) => (
          <RateField key={type} type={type} value={rates[type]} onChange={(v) => onChange(type, v)}
            notBilled={!!notBilled[type]} onNotBilled={(v) => onNotBilled(type, v)} readOnly={readOnly} />
        ))}
      </div>
      {!readOnly && <small className="field-hint">
        Enter the provider's current published price. <span className="price-required">*</span> needs a
        rate or "not billed". A rate left blank means nobody has said what it costs, and a run that
        reports it stops with an unknown cost.
      </small>}
    </>
  );
}

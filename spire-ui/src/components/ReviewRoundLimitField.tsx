import { useId } from 'react';
import type { ReviewRoundLimit } from '../reviewRoundLimitApi';
import SettingField from './SettingField';

export const ROUND_LIMIT_MIN = 2;
export const ROUND_LIMIT_MAX = 20;

/** The server's refusal, word for word, so the form and the server say the same thing. */
export const ROUND_LIMIT_REFUSED = 'Enter 0, or a round from 2 to 20.';

/** Blank when unset, so the default round-trips as blank rather than as 8. */
export function roundLimitText(stored: ReviewRoundLimit): string {
  return stored.roundLimit == null ? '' : String(stored.roundLimit);
}

/** A blank field is valid (the default); anything else must be 0 or a whole number from 2 to 20. */
export function validateRoundLimit(text: string): string | null {
  const raw = text.trim();
  if (raw === '') return null;
  const parsed = Number(raw);
  if (!Number.isInteger(parsed)) return ROUND_LIMIT_REFUSED;
  if (parsed === 0) return null;
  return parsed < ROUND_LIMIT_MIN || parsed > ROUND_LIMIT_MAX ? ROUND_LIMIT_REFUSED : null;
}

/** Only call once {@link validateRoundLimit} has returned `null`. A blank field sends `null`, never `0`. */
export function roundLimitPayload(text: string): ReviewRoundLimit {
  const raw = text.trim();
  return { roundLimit: raw === '' ? null : Number(raw) };
}

const HINT =
  'From this round the bot opens only new Blockers, and new Majors on changed lines; other findings are counted. ' +
  '0 means never. Default 8.';

/** Shown while the stored row is not a valid limit; reviews meanwhile use 8. */
export const INVALID_STORED_ROUND_LIMIT = 'The stored value is invalid; save to clear it or enter a new number';

interface Props {
  value: string;
  disabled?: boolean;
  /** The stored row is not a valid limit, so a Save is sent even when the field stays blank. */
  invalidStored?: boolean;
  onChange: (value: string) => void;
}

/** The round limit. Controlled: {@link SettingsGeneral} owns the state and Save. */
export default function ReviewRoundLimitField({ value, disabled, invalidStored, onChange }: Props) {
  const inputId = useId();
  return (
    <div className="settings-fields">
      <SettingField label="Round limit" scope="code review" hint={HINT} inputId={inputId}>
        <input
          id={inputId}
          type="number"
          min={0}
          max={ROUND_LIMIT_MAX}
          step={1}
          placeholder="8"
          value={value}
          disabled={disabled}
          onChange={(e) => onChange(e.target.value)}
        />
      </SettingField>
      <p className="prov-sub">0 means never. Empty means 8.</p>
      {invalidStored && <p className="prov-error">{INVALID_STORED_ROUND_LIMIT}</p>}
    </div>
  );
}

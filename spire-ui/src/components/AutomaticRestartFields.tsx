import { useId } from 'react';
import type { AutomaticRestart, StoredAutomaticRestart } from '../automaticRestartApi';
import SettingField from './SettingField';

/** The group as the form holds it: numbers as text, so a half-typed value is refused rather than read as 0. */
export interface AutomaticRestartValues {
  skipped: boolean;
  failed: boolean;
  intervalMinutes: string;
  windowHours: string;
  maximum: string;
}

/** The server's refusals, word for word, so the form and the server say the same thing. */
export const INTERVAL_REFUSED = 'Check every: enter a whole number from 5 to 1440 minutes.';
export const WINDOW_REFUSED = 'Stop checking after: enter a whole number from 1 to 168 hours.';
export const MAXIMUM_REFUSED = 'Maximum restarts: enter a whole number from 1 to 10.';
export const INTERVAL_PAST_WINDOW = 'Check every must not be longer than Stop checking after.';

/** Shown while the stored row cannot be used; the fields show the defaults and nothing restarts. */
export const INVALID_STORED_RESTART = 'The stored value is invalid, so nothing restarts by itself. Save to replace it.';

export function restartValues(stored: StoredAutomaticRestart): AutomaticRestartValues {
  return {
    skipped: stored.skipped,
    failed: stored.failed,
    intervalMinutes: String(stored.intervalMinutes),
    windowHours: String(stored.windowHours),
    maximum: String(stored.maximum),
  };
}

function wholeBetween(text: string, lowest: number, highest: number): boolean {
  const raw = text.trim();
  const value = Number(raw);
  return raw !== '' && Number.isInteger(value) && value >= lowest && value <= highest;
}

export function validateRestart(values: AutomaticRestartValues): string | null {
  if (!wholeBetween(values.intervalMinutes, 5, 1440)) return INTERVAL_REFUSED;
  if (!wholeBetween(values.windowHours, 1, 168)) return WINDOW_REFUSED;
  if (!wholeBetween(values.maximum, 1, 10)) return MAXIMUM_REFUSED;
  return Number(values.intervalMinutes) > Number(values.windowHours) * 60 ? INTERVAL_PAST_WINDOW : null;
}

/** Only call once {@link validateRestart} has returned `null`. */
export function restartPayload(values: AutomaticRestartValues): AutomaticRestart {
  return {
    skipped: values.skipped,
    failed: values.failed,
    intervalMinutes: Number(values.intervalMinutes),
    windowHours: Number(values.windowHours),
    maximum: Number(values.maximum),
  };
}

const SKIPPED_HINT = 'A review skipped because its checks failed starts when they pass on the same commit.';
const FAILED_HINT =
  'A review that failed for a cause that can go away, such as a lost node, starts again on the same commit. ' +
  'Each restart can be paid for. A refused key or a reached limit waits for a person.';
const INTERVAL_HINT = 'The wait before each check of a skipped review and before each restart of a failed one.';
const WINDOW_HINT =
  'This limits the timed check only. A CI result that arrives later still starts a skipped review.';
const MAXIMUM_HINT = 'For each commit, failed reviews only. A re-run by a person starts the count again.';

interface NumberFieldProps {
  label: string;
  hint: string;
  min: number;
  max: number;
  value: string;
  disabled?: boolean;
  onChange: (value: string) => void;
}

function NumberField({ label, hint, min, max, value, disabled, onChange }: NumberFieldProps) {
  const inputId = useId();
  return (
    <SettingField label={label} scope="automatic restart" hint={hint} inputId={inputId}>
      <input
        id={inputId}
        type="number"
        min={min}
        max={max}
        step={1}
        value={value}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
      />
    </SettingField>
  );
}

interface SwitchFieldProps {
  label: string;
  hint: string;
  checked: boolean;
  disabled?: boolean;
  onChange: (checked: boolean) => void;
}

function SwitchField({ label, hint, checked, disabled, onChange }: SwitchFieldProps) {
  const inputId = useId();
  return (
    <SettingField label={label} scope="automatic restart" hint={hint} inputId={inputId}>
      <input
        id={inputId}
        type="checkbox"
        checked={checked}
        disabled={disabled}
        onChange={(e) => onChange(e.target.checked)}
      />
    </SettingField>
  );
}

interface Props {
  value: AutomaticRestartValues;
  disabled?: boolean;
  invalidStored?: boolean;
  onChange: (value: AutomaticRestartValues) => void;
}

/** The "Automatic restart" group. Controlled: {@link SettingsGeneral} owns the state and Save. */
export default function AutomaticRestartFields({ value, disabled, invalidStored, onChange }: Props) {
  return (
    <div className="settings-fields">
      <SwitchField label="Skipped reviews, when CI turns green" hint={SKIPPED_HINT} checked={value.skipped}
        disabled={disabled} onChange={(skipped) => onChange({ ...value, skipped })} />
      <SwitchField label="Failed reviews, when the cause can go away" hint={FAILED_HINT} checked={value.failed}
        disabled={disabled} onChange={(failed) => onChange({ ...value, failed })} />
      <NumberField label="Check every (minutes)" hint={INTERVAL_HINT} min={5} max={1440} value={value.intervalMinutes}
        disabled={disabled} onChange={(intervalMinutes) => onChange({ ...value, intervalMinutes })} />
      <NumberField label="Stop checking after (hours)" hint={WINDOW_HINT} min={1} max={168} value={value.windowHours}
        disabled={disabled} onChange={(windowHours) => onChange({ ...value, windowHours })} />
      <NumberField label="Maximum restarts" hint={MAXIMUM_HINT} min={1} max={10} value={value.maximum}
        disabled={disabled} onChange={(maximum) => onChange({ ...value, maximum })} />
      {invalidStored && <p className="prov-error">{INVALID_STORED_RESTART}</p>}
    </div>
  );
}

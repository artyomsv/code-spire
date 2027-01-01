import { useId } from 'react';
import { type CheckLogLimit, MAX_CHECK_LOG_KIB as MAX_KIB } from '../checkLogLimitApi';
import SettingField from './SettingField';

const MIN_KIB = 16;
const DEFAULT_KIB = MAX_KIB;

/** The server's refusal, word for word, so the form and the server say the same thing. */
export const CHECK_LOG_LIMIT_REFUSED = `CI log limit must be a whole number of KiB from ${MIN_KIB} to ${MAX_KIB}, or empty for ${DEFAULT_KIB}.`;

/** Blank when unset, so the default round-trips as blank rather than as a number. */
export function checkLogLimitText(stored: CheckLogLimit): string {
  return stored.limitKib == null ? '' : String(stored.limitKib);
}

export function validateCheckLogLimit(text: string): string | null {
  const raw = text.trim();
  if (raw === '') return null;
  const parsed = /^\d+$/.test(raw) ? Number(raw) : NaN;
  return parsed >= MIN_KIB && parsed <= MAX_KIB ? null : CHECK_LOG_LIMIT_REFUSED;
}

/** Only call once {@link validateCheckLogLimit} has returned `null`. A blank field sends `null`, never `0`. */
export function checkLogLimitPayload(text: string): CheckLogLimit {
  const raw = text.trim();
  return { limitKib: raw === '' ? null : Number(raw) };
}

const HINT =
  'Each repair scans from the start of each failed job’s log. If the size or time limit stops a scan, the repair prompt identifies the job and keeps only confirmed failed steps. ' +
  `Enter ${MIN_KIB} to ${MAX_KIB} KiB or leave blank for ${DEFAULT_KIB} KiB. ` +
  'For each job, the prompt lists up to 16 distinct failing tests followed by up to four source diagnostics. It reports how many additional distinct test names it omitted. ' +
  'Saved limits apply to the next repair and stay in effect until changed or cleared.';

interface Props {
  value: string;
  disabled?: boolean;
  /** The stored row is not a valid limit, so a Save is sent even when the field stays blank. */
  invalidStored?: boolean;
  onChange: (value: string) => void;
}

/** The CI log limit. A text input: a number input reports an unfinished "1e" as empty, which would clear the setting. Controlled: {@link SettingsGeneral} owns the state and Save. */
export default function CheckLogLimitField({ value, disabled, invalidStored, onChange }: Props) {
  const inputId = useId();
  return (
    <div className="settings-fields">
      <SettingField label="CI log limit (KiB)" scope="factory" hint={HINT} inputId={inputId}>
        <input
          id={inputId}
          type="text"
          inputMode="numeric"
          placeholder={String(DEFAULT_KIB)}
          value={value}
          disabled={disabled}
          onChange={(e) => onChange(e.target.value)}
        />
      </SettingField>
      <p className="prov-sub">Scan each failed job’s log from the start. Size and time limits can give partial results from confirmed failed steps. Enter {MIN_KIB} to {MAX_KIB} KiB. Empty means {DEFAULT_KIB} KiB.</p>
      {invalidStored && <p className="prov-error">The stored value is invalid. Repairs use {DEFAULT_KIB} KiB. Save to clear it or enter a new number.</p>}
    </div>
  );
}

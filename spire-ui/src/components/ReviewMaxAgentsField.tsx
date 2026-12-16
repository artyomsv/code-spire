import { useId } from 'react';
import type { ReviewMaxAgents } from '../reviewMaxAgentsApi';
import SettingField from './SettingField';

export const REVIEW_MAX_AGENTS_LIMIT = 16;

/** The server's refusal, word for word, so the form and the server say the same thing. */
export const MAX_AGENTS_REFUSED = 'Max repository agents must be a whole number from 0 to 16, or empty for 4.';

/** Blank when unset, so the default round-trips as blank rather than as 4. */
export function maxAgentsText(stored: ReviewMaxAgents): string {
  return stored.maxAgents == null ? '' : String(stored.maxAgents);
}

/** A blank field is valid (the default); anything else must be a whole number from 0 to 16. */
export function validateMaxAgents(text: string): string | null {
  const raw = text.trim();
  if (raw === '') return null;
  const parsed = Number(raw);
  if (!Number.isInteger(parsed) || parsed < 0 || parsed > REVIEW_MAX_AGENTS_LIMIT) return MAX_AGENTS_REFUSED;
  return null;
}

/** Only call once {@link validateMaxAgents} has returned `null`. A blank field sends `null`, never `0`. */
export function maxAgentsPayload(text: string): ReviewMaxAgents {
  const raw = text.trim();
  return { maxAgents: raw === '' ? null : Number(raw) };
}

const HINT =
  'How many repository agents (files in .codespire.d/ with kind: agent) one review runs at most, from 0 to 16. ' +
  'Built-in agents are not counted. Empty means 4. Agents over the limit are named in the review and not run.';

/** Shown while the stored row is not a valid cap; reviews meanwhile run 4 repository agents. */
export const INVALID_STORED_MAX_AGENTS = 'The stored value is invalid; save to clear it or enter a new number';

interface Props {
  value: string;
  disabled?: boolean;
  /** The stored row is not a valid cap, so a Save is sent even when the field stays blank. */
  invalidStored?: boolean;
  onChange: (value: string) => void;
}

/** Max repository agents per review. Controlled: {@link SettingsGeneral} owns the state and Save. */
export default function ReviewMaxAgentsField({ value, disabled, invalidStored, onChange }: Props) {
  const inputId = useId();
  return (
    <div className="settings-fields">
      <SettingField label="Max repository agents per review" scope="code review" hint={HINT} inputId={inputId}>
        <input
          id={inputId}
          type="number"
          min={0}
          max={REVIEW_MAX_AGENTS_LIMIT}
          step={1}
          placeholder="4"
          value={value}
          disabled={disabled}
          onChange={(e) => onChange(e.target.value)}
        />
      </SettingField>
      <p className="prov-sub">Built-in agents are not counted. Empty means 4.</p>
      {invalidStored && <p className="prov-error">{INVALID_STORED_MAX_AGENTS}</p>}
    </div>
  );
}

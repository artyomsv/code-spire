import type { RefObject } from 'react';
import type { PromptVariable } from '../api';
import AutoTextarea from './AutoTextarea';

/** The longest lens addition the server accepts (PromptValidation.LENS_ADDITION_MAX_CHARS). */
export const LENS_ADDITION_MAX_CHARS = 2000;

/**
 * A lens addition (review quality increment 2b): the locked lens it is added under, and one field. No body and no
 * variables. The field stops at the server's limit, and a longer value (a stored one, say) is named before Save.
 */
export function LensAdditionFields(props: {
  locked: string;
  value: string;
  onChange: (value: string) => void;
  disabled: boolean;
}) {
  const over = props.value.length > LENS_ADDITION_MAX_CHARS;
  return (
    <>
      <div className="ctx-preview-item">
        <div className="ctx-preview-title">The built-in lens (locked, always included)</div>
        <pre className="ctx-preview-body">{props.locked}</pre>
      </div>
      <label className="field">
        <span>Lines added to this lens</span>
        <AutoTextarea
          value={props.value}
          onChange={(e) => props.onChange(e.target.value)}
          rows={4}
          maxLength={LENS_ADDITION_MAX_CHARS}
          disabled={props.disabled}
        />
        <small className="field-hint">
          One check per line, for example &quot;- Every new endpoint logs who called it.&quot; Added under the lens
          above; {props.value.length} of {LENS_ADDITION_MAX_CHARS} characters.
        </small>
      </label>
      {over && (
        <div className="modal-msg modal-error" role="alert">
          A lens addition is at most {LENS_ADDITION_MAX_CHARS} characters.
        </div>
      )}
    </>
  );
}

/** A call prompt's editable parts: the system instructions, the body, its variables and the locked suffix. */
export function TemplateFields(props: {
  system: string;
  onSystemChange: (value: string) => void;
  body: string;
  onBodyChange: (value: string) => void;
  bodyRef: RefObject<HTMLTextAreaElement | null>;
  palette: PromptVariable[];
  onInsert: (name: string) => void;
  locked: string;
  disabled: boolean;
}) {
  return (
    <>
      <label className="field">
        <span>Instructions (system)</span>
        <AutoTextarea value={props.system} onChange={(e) => props.onSystemChange(e.target.value)} rows={4} disabled={props.disabled} />
        <small className="field-hint">Persona and instructions — variables may only appear in the body.</small>
      </label>

      <label className="field">
        <span>Body</span>
        <AutoTextarea
          ref={props.bodyRef}
          className="mono"
          value={props.body}
          onChange={(e) => props.onBodyChange(e.target.value)}
          rows={10}
          disabled={props.disabled}
        />
      </label>

      <div className="chips">
        {props.palette.map((v) => (
          <button
            key={v.name}
            type="button"
            className="chip"
            onClick={() => props.onInsert(v.name)}
            disabled={props.disabled}
            title={v.description}
          >
            {`{{${v.name}}}`}
            {v.required && <span className="n">required</span>}
            {v.fenced && <span className="n">fenced</span>}
          </button>
        ))}
      </div>

      <div className="ctx-preview-item">
        <div className="ctx-preview-title">Always appended to the system instructions (locked)</div>
        <pre className="ctx-preview-body">{props.locked}</pre>
      </div>
    </>
  );
}

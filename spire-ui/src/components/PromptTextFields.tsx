import type { RefObject } from 'react';
import type { PromptVariable } from '../api';
import AutoTextarea from './AutoTextarea';

/** The longest lens addition the server accepts (PromptValidation.LENS_ADDITION_MAX_CHARS). */
export const LENS_ADDITION_MAX_CHARS = 2000;

/** A read-only block of locked prompt text under its title. */
function LockedText({ title, text }: { title: string; text: string }) {
  return (
    <div className="ctx-preview-item">
      <div className="ctx-preview-title">{title}</div>
      <pre className="ctx-preview-body">{text}</pre>
    </div>
  );
}

/** One editable text field with its label and hint. */
interface EditableText {
  value: string;
  onChange: (value: string) => void;
}

function LensField({ text, disabled }: { text: EditableText; disabled: boolean }) {
  return (
    <label className="field">
      <span>Lines added to this lens</span>
      <AutoTextarea
        value={text.value}
        onChange={(e) => text.onChange(e.target.value)}
        rows={4}
        maxLength={LENS_ADDITION_MAX_CHARS}
        disabled={disabled}
      />
      <small className="field-hint">
        One check per line, for example &quot;- Every new endpoint logs who called it.&quot; Added under the lens
        above; {text.value.length} of {LENS_ADDITION_MAX_CHARS} characters.
      </small>
    </label>
  );
}

/**
 * A lens addition (review quality increment 2b): the locked lens it is added under, and one field. No body and no
 * variables. The field stops at the server's limit, and a longer value (a stored one, say) is named before Save.
 */
export function LensAdditionFields({ locked, text, disabled }: { locked: string; text: EditableText; disabled: boolean }) {
  return (
    <>
      <LockedText title="The built-in lens (locked, always included)" text={locked} />
      <LensField text={text} disabled={disabled} />
      {text.value.length > LENS_ADDITION_MAX_CHARS && (
        <div className="modal-msg modal-error" role="alert">
          A lens addition is at most {LENS_ADDITION_MAX_CHARS} characters.
        </div>
      )}
    </>
  );
}

/** The body's variables: the palette shown as chips, and where a chosen one is inserted. */
export interface BodyVariables {
  bodyRef: RefObject<HTMLTextAreaElement | null>;
  palette: PromptVariable[];
  onInsert: (name: string) => void;
}

function VariableChips({ variables, disabled }: { variables: BodyVariables; disabled: boolean }) {
  return (
    <div className="chips">
      {variables.palette.map((v) => (
        <button
          key={v.name}
          type="button"
          className="chip"
          onClick={() => variables.onInsert(v.name)}
          disabled={disabled}
          title={v.description}
        >
          {`{{${v.name}}}`}
          {v.required && <span className="n">required</span>}
          {v.fenced && <span className="n">fenced</span>}
        </button>
      ))}
    </div>
  );
}

function BodyField({ text, bodyRef, disabled }: { text: EditableText; bodyRef: BodyVariables['bodyRef']; disabled: boolean }) {
  return (
    <label className="field">
      <span>Body</span>
      <AutoTextarea
        ref={bodyRef}
        className="mono"
        value={text.value}
        onChange={(e) => text.onChange(e.target.value)}
        rows={10}
        disabled={disabled}
      />
    </label>
  );
}

/** A call prompt's editable parts: the system instructions, the body, its variables and the locked suffix. */
export function TemplateFields(props: {
  system: EditableText;
  body: EditableText;
  variables: BodyVariables;
  locked: string;
  disabled: boolean;
}) {
  return (
    <>
      <label className="field">
        <span>Instructions (system)</span>
        <AutoTextarea value={props.system.value} onChange={(e) => props.system.onChange(e.target.value)} rows={4} disabled={props.disabled} />
        <small className="field-hint">Persona and instructions — variables may only appear in the body.</small>
      </label>
      <BodyField text={props.body} bodyRef={props.variables.bodyRef} disabled={props.disabled} />
      <VariableChips variables={props.variables} disabled={props.disabled} />
      <LockedText title="Always appended to the system instructions (locked)" text={props.locked} />
    </>
  );
}

import { useId, type Ref } from 'react';
import SettingField from '../SettingField';
import { hasPassed, nameOf, needsSecret, testText, type RegistryField } from './registryWords';
import { useRegistryForm, type FormTask, type RegistryFormOptions, type RegistryFormState } from './useRegistryForm';

interface RegistryFormProps extends RegistryFormOptions {
  /** What this form does now. The page locks the form also while the list works. */
  task: FormTask | null;
  onClose: () => void;
}

interface FieldProps {
  label: string;
  hint: string;
  inputRef: Ref<HTMLInputElement>;
  isRequired?: boolean;
  isWrong: boolean;
  /** The text on the page that says more about this field. */
  describedBy?: string;
  placeholder?: string;
  /** Absent for the secret, which stays in its input. */
  value?: string;
  isSecret?: boolean;
  onType: (value: string) => void;
}

function Field({ label, hint, inputRef, isRequired, isWrong, describedBy, placeholder, value, isSecret, onType }: FieldProps) {
  const id = useId();
  return (
    <SettingField label={label} scope="image registry" hint={hint} inputId={id}>
      <input id={id} ref={inputRef} type={isSecret ? 'password' : 'text'} autoComplete={isSecret ? 'new-password' : 'off'}
        autoCapitalize="none" spellCheck={false} placeholder={placeholder} value={value} aria-required={isRequired}
        aria-invalid={isWrong || undefined} aria-describedby={describedBy} onChange={e => onType(e.target.value)} />
    </SettingField>
  );
}

/** Why an edit asks for the secret again, or null when the saved one is used. */
function secretNote({ saved, typed }: RegistryFormState): string | null {
  if (!saved || !needsSecret(typed, saved)) return null;
  return saved.secretSet === true
    ? 'The address, the path or the user name is not the saved one, so type the secret again.'
    : 'The saved secret or the saved address cannot be used. Check each field, and type the secret again.';
}

function StatusNotes({ state, task, errorId }: { state: RegistryFormState; task: FormTask | null; errorId: string }) {
  const { saved, tested, error, isStale } = state;
  return (
    <>
      {task === 'test' && (
        <p className="factory-note" role="status">The app saves a tiny image there and reads it back. This can take 30 seconds.</p>
      )}
      {tested && (hasPassed(tested)
        ? <div className="modal-msg modal-ok" role="status">{testText(tested)}</div>
        : <div className="modal-msg modal-error" role="alert">{testText(tested)}</div>)}
      {isStale && saved && (
        <div className="modal-msg modal-error" role="alert">
          Somebody else changed this registry, so yours was not saved. It is now {nameOf(saved)}, and the app signs in as{' '}
          {saved.username}. What you typed is still here. Save again to replace it.
        </div>
      )}
      {error && <p id={errorId} className="prov-error" role="alert">{error}</p>}
    </>
  );
}

/** Adds a registry, or changes one in place. A typed secret stays in its input: state knows only that it is there. */
export default function RegistryForm({ task, onClose, ...options }: RegistryFormProps) {
  const { state, inputs, change, typeSecret, save, test } = useRegistryForm(options);
  const { isBusy, initial } = options;
  const { typed, wrong, saved } = state;
  const errorId = useId();
  const noteId = useId();
  const note = secretNote(state);
  const about = (field: RegistryField) => ({ isWrong: wrong === field, describedBy: wrong === field ? errorId : undefined });
  const title = initial ? 'Edit registry' : 'Add a registry';
  return (
    <div className="card">
      <div className="prov-head"><h2 className="prov-title">{title}</h2></div>
      <div className="registry-form">
        <fieldset className="form-lock field-row-2" aria-label={title} disabled={isBusy}>
          <Field label="Address" inputRef={inputs.address} isRequired {...about('address')} placeholder="registry.example.com"
            hint="Required. The host of the registry, with its port when it has one. It is called over HTTPS only."
            value={typed.address} onType={address => change({ address })} />
          <Field label="Path" inputRef={inputs.path} {...about('path')} placeholder="team/checks"
            hint="Optional. Where the images are in the registry, in lower case. Empty means the top of the registry."
            value={typed.path} onType={path => change({ path })} />
          <Field label="User name" inputRef={inputs.username} isRequired {...about('username')}
            hint="Required. It needs the right to save and read images at this path."
            value={typed.username} onType={username => change({ username })} />
          <Field label="Secret" inputRef={inputs.secret} isRequired={needsSecret(typed, saved)} isSecret
            isWrong={wrong === 'secret'} describedBy={wrong === 'secret' ? errorId : note ? noteId : undefined}
            hint="The password or the token of this user. A saved one can be replaced, and never read back."
            placeholder={needsSecret(typed, saved) ? '' : 'Saved. Type to replace it'} onType={typeSecret} />
        </fieldset>
        <div className="registry-notes" aria-live="polite">
          {note && <p id={noteId} className="factory-note">{note}</p>}
          <p className="factory-note">The secret is stored encrypted and never shown again. A check cannot read it.</p>
        </div>
        <StatusNotes state={state} task={task} errorId={errorId} />
        <div className="prov-actions">
          <button type="button" className="btn-ghost" disabled={isBusy} onClick={e => test(e.currentTarget)}>{task === 'test' ? 'Testing…' : 'Test'}</button>
          <button type="button" className="btn" disabled={isBusy} onClick={e => save(e.currentTarget)}>{task === 'save' ? 'Saving…' : 'Save registry'}</button>
          {initial && <button type="button" className="btn-ghost" disabled={isBusy} onClick={onClose}>Cancel</button>}
        </div>
      </div>
    </div>
  );
}

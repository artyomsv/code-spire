import { useId, type Ref, type RefObject } from 'react';
import type { BuildStoreSetting, SavedPlace } from '../buildStoreApi';
import { hidesKeyFields, savedKeysFor, type BuildStoreForm } from './buildStoreForm';
import SettingField from './SettingField';

/** The two inputs that hold typed keys. A key is nowhere else on the page: state knows only that something is there. */
export interface KeyInputs {
  accessKey: RefObject<HTMLInputElement | null>;
  secretKey: RefObject<HTMLInputElement | null>;
}

interface KeyFieldsProps {
  form: BuildStoreForm;
  saved: BuildStoreSetting;
  inputs: KeyInputs;
  change: (changed: Partial<BuildStoreForm>) => void;
}

interface KeyInputProps {
  label: string;
  hint: string;
  inputRef: Ref<HTMLInputElement>;
  onTyped: () => void;
}

/** Hidden while it is typed, and never offered to or by the browser's password store. */
function KeyInput({ label, hint, inputRef, onTyped }: KeyInputProps) {
  const id = useId();
  return (
    <SettingField label={label} scope="build storage" hint={hint} inputId={id}>
      <input id={id} type="password" autoComplete="new-password" spellCheck={false} ref={inputRef} onChange={onTyped} />
    </SettingField>
  );
}

/** Which keys a test and a save use: the saved ones, named by their end, or the ones that are typed here. */
export default function BuildStoreKeyFields({ form, saved, inputs, change }: KeyFieldsProps) {
  const usable = savedKeysFor(form, saved);
  if (hidesKeyFields(form, usable)) {
    return <SavedKeys end={usable?.accessKeyEnd ?? null} onReplace={() => change({ replacing: true })} />;
  }
  const typed = () => change({
    keysTyped: [inputs.accessKey, inputs.secretKey].some(input => input.current?.value.trim()),
    replacing: true,
  });
  return (
    <>
      {usable && !usable.secretSet && (
        <p className="prov-error">The saved keys cannot be read. Enter both keys again.</p>
      )}
      <div className="settings-fields">
        <KeyInput label="Access key" inputRef={inputs.accessKey} onTyped={typed}
          hint="The name of the key. It needs the right to write, read and delete under the path, and to list the bucket." />
        <KeyInput label="Secret key" inputRef={inputs.secretKey} onTyped={typed}
          hint="It is stored encrypted and never shown again." />
      </div>
      <p className="prov-sub">{whatToEnter(usable)}</p>
    </>
  );
}

function whatToEnter(usable: SavedPlace | null): string {
  if (!usable) return 'Enter both keys. No keys are saved for this address, bucket and path-style choice.';
  if (!usable.secretSet) return 'Enter both keys.';
  const end = usable.accessKeyEnd ? ` The access key ends in ${usable.accessKeyEnd}.` : '';
  return `Enter both keys, or leave both empty to use the saved ones.${end}`;
}

function SavedKeys({ end, onReplace }: { end: string | null; onReplace: () => void }) {
  return (
    <div className="secret-row">
      <span className="field-static">Keys are saved{end ? `. The access key ends in ${end}` : ''}.</span>
      <button type="button" className="btn-ghost" onClick={onReplace}>Replace the keys</button>
    </div>
  );
}

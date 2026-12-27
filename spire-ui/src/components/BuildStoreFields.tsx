import { useId } from 'react';
import type { BuildStoreKind, BuildStoreSetting } from '../buildStoreApi';
import BuildStoreKeyFields, { type KeyInputs } from './BuildStoreKeyFields';
import { isPlainHttp, usesPathStyle, type BuildStoreForm } from './buildStoreForm';
import SettingField from './SettingField';

const CHOICES: Record<BuildStoreKind, string> = { DISK: 'Disk (default)', S3: 'S3' };

interface LocationProps {
  form: BuildStoreForm;
  change: (changed: Partial<BuildStoreForm>) => void;
}

interface Props extends LocationProps {
  saved: BuildStoreSetting;
  keyInputs: KeyInputs;
}

interface TextFieldProps {
  label: string;
  hint: string;
  value: string;
  placeholder?: string;
  onChange: (value: string) => void;
}

function TextField({ label, hint, value, placeholder, onChange }: TextFieldProps) {
  const id = useId();
  return (
    <SettingField label={label} scope="build storage" hint={hint} inputId={id}>
      <input
        id={id}
        type="text"
        autoComplete="off"
        spellCheck={false}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
    </SettingField>
  );
}

/** Where finished builds are kept: the choice, and the fields of a store. {@link BuildStoreCard} owns the state. */
export default function BuildStoreFields({ form, saved, keyInputs, change }: Props) {
  const name = useId();
  return (
    <>
      {(Object.keys(CHOICES) as BuildStoreKind[]).map((kind) => (
        <label key={kind} className="field-check">
          <input type="radio" name={name} checked={form.kind === kind} onChange={() => change({ kind })} />
          <span>{CHOICES[kind]}</span>
        </label>
      ))}
      {form.kind === 'S3' && <StoreFields form={form} saved={saved} keyInputs={keyInputs} change={change} />}
    </>
  );
}

function StoreFields({ form, saved, keyInputs, change }: Props) {
  return (
    <>
      <LocationFields form={form} change={change} />
      {isPlainHttp(form) && (
        <p className="prov-error">
          http:// is not encrypted. The builds are, before they are sent, so nobody on the network can read them. But
          who sees a request can use its signed link to replace a build. Use it only for a private address.
        </p>
      )}
      <BuildStoreKeyFields form={form} saved={saved} inputs={keyInputs} change={change} />
      <label className="field-check">
        <input
          type="checkbox"
          checked={usesPathStyle(form)}
          onChange={(e) => change({ pathStyle: e.target.checked })}
        />
        <span>Path-style address: the bucket is in the path, not in the host name. AWS wants this off.</span>
      </label>
    </>
  );
}

function LocationFields({ form, change }: LocationProps) {
  return (
    <div className="settings-fields">
      <TextField
        label="Address"
        hint="The address of the store, without the bucket. It starts with https://. http:// works only for a private address."
        placeholder="https://s3.example.com"
        value={form.endpoint}
        onChange={(endpoint) => change({ endpoint })}
      />
      <TextField
        label="Region"
        hint="The region of the bucket. Many stores that are not AWS ignore it. Empty means us-east-1."
        placeholder="us-east-1"
        value={form.region}
        onChange={(region) => change({ region })}
      />
      <TextField
        label="Bucket"
        hint="The bucket must exist already. Use one that nothing else writes to."
        value={form.bucket}
        onChange={(bucket) => change({ bucket })}
      />
      <TextField
        label="Path"
        hint="A folder in the bucket, with no slash in front. Empty means the top of the bucket."
        placeholder="builds"
        value={form.path}
        onChange={(path) => change({ path })}
      />
    </div>
  );
}

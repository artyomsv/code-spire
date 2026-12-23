import { useId } from 'react';
import type { BuildStoreKind, BuildStoreSetting } from '../buildStoreApi';
import { hidesKeyFields, isPlainHttp, usesPathStyle, type BuildStoreForm } from './buildStoreForm';
import SettingField from './SettingField';

const CHOICES: Record<BuildStoreKind, string> = { DISK: 'Disk (default)', S3: 'S3' };

interface Props {
  form: BuildStoreForm;
  saved: BuildStoreSetting;
  change: (changed: Partial<BuildStoreForm>) => void;
}

interface TextFieldProps {
  label: string;
  hint: string;
  value: string;
  placeholder?: string;
  /** A key: hidden while it is typed, and never offered to or by the browser's password store. */
  secret?: boolean;
  onChange: (value: string) => void;
}

function TextField({ label, hint, value, placeholder, secret, onChange }: TextFieldProps) {
  const id = useId();
  return (
    <SettingField label={label} scope="build storage" hint={hint} inputId={id}>
      <input
        id={id}
        type={secret ? 'password' : 'text'}
        autoComplete={secret ? 'new-password' : 'off'}
        spellCheck={false}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
    </SettingField>
  );
}

/** Where finished builds are kept: the choice, and the fields of a store. {@link BuildStoreCard} owns the state. */
export default function BuildStoreFields({ form, saved, change }: Props) {
  const name = useId();
  return (
    <>
      {(Object.keys(CHOICES) as BuildStoreKind[]).map((kind) => (
        <label key={kind} className="field-check">
          <input type="radio" name={name} checked={form.kind === kind} onChange={() => change({ kind })} />
          <span>{CHOICES[kind]}</span>
        </label>
      ))}
      {form.kind === 'S3' && <StoreFields form={form} saved={saved} change={change} />}
    </>
  );
}

function StoreFields({ form, saved, change }: Props) {
  return (
    <>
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
      {isPlainHttp(form) && (
        <p className="prov-error">
          http:// is not encrypted: everyone on the network between here and the store can read the builds. Use it only
          for a private address.
        </p>
      )}
      <KeyFields form={form} saved={saved} change={change} />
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

function KeyFields({ form, saved, change }: Props) {
  if (hidesKeyFields(form, saved)) {
    return (
      <div className="secret-row">
        <span className="field-static">
          Keys are saved{saved.accessKeyEnd ? `. The access key ends in ${saved.accessKeyEnd}` : ''}.
        </span>
        <button type="button" className="btn-ghost" onClick={() => change({ replacing: true })}>
          Replace the keys
        </button>
      </div>
    );
  }
  return (
    <>
      {saved.kind === 'S3' && !saved.secretSet && (
        <p className="prov-error">The saved keys cannot be read. Enter both keys again.</p>
      )}
      <div className="settings-fields">
        <TextField
          label="Access key"
          hint="The name of the key. It needs the right to write, read and delete under the path, and to list the bucket."
          secret
          value={form.accessKey}
          onChange={(accessKey) => change({ accessKey })}
        />
        <TextField
          label="Secret key"
          hint="It is stored encrypted and never shown again."
          secret
          value={form.secretKey}
          onChange={(secretKey) => change({ secretKey })}
        />
      </div>
      <p className="prov-sub">
        Enter both keys. Leave both empty only to use the keys that are saved for this address and bucket.
      </p>
    </>
  );
}

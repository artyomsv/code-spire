import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  buildStoreKey,
  getBuildStore,
  putBuildStore,
  StaleBuildStoreError,
  testBuildStore,
  type BuildStoreSetting,
  type BuildStoreTestResult,
} from '../buildStoreApi';
import { writeLive } from '../liveCache';
import BuildStoreFields from './BuildStoreFields';
import { describe, formOf, isChanged, testMessage, valuesOf, type BuildStoreForm } from './buildStoreForm';

const messageOf = (failure: unknown) => (failure instanceof Error ? failure.message : String(failure));

/**
 * Settings → General → Build storage. It saves on its own, apart from the form above it: a store can be tried before it
 * is saved, and its keys must not sit in a form that saves other things.
 */
export default function BuildStoreCard() {
  const read = useQuery({ queryKey: buildStoreKey, queryFn: getBuildStore });
  // The form starts from a read made on this visit. The first one stays: a later read never replaces what is typed.
  const fresh = read.isFetchedAfterMount && read.isSuccess ? read.data : undefined;
  const [first, setFirst] = useState<BuildStoreSetting | null>(null);
  useEffect(() => {
    if (fresh) setFirst((current) => current ?? fresh);
  }, [fresh]);
  return (
    <div className="card">
      <div className="prov-head">
        <h2 className="prov-title">Build storage</h2>
      </div>
      <div style={{ padding: '4px 18px 18px' }}>
        <p className="prov-sub">
          Where a finished build is kept while it waits. Today every build is still kept on disk, also with S3 chosen: a
          later version starts to use the bucket. You can set and test it now.
        </p>
        {first ? (
          <BuildStoreEditor initial={first} />
        ) : read.error ? (
          <p className="prov-error">{messageOf(read.error)}</p>
        ) : (
          <p className="prov-sub">Reading the build storage…</p>
        )}
      </div>
    </div>
  );
}

function BuildStoreEditor({ initial }: { initial: BuildStoreSetting }) {
  const client = useQueryClient();
  const [saved, setSaved] = useState(initial);
  const [form, setForm] = useState<BuildStoreForm>(() => formOf(initial));
  const [busy, setBusy] = useState<'save' | 'test' | null>(null);
  const [tested, setTested] = useState<BuildStoreTestResult | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [stale, setStale] = useState(false);
  // State is set a render later, so a fast second click would still see the button as free.
  const working = useRef(false);

  /** A test speaks only about the values it was made with. */
  function change(changed: Partial<BuildStoreForm>) {
    setForm((current) => ({ ...current, ...changed }));
    setTested(null);
    setNotice(null);
    setError(null);
  }

  function show(setting: BuildStoreSetting) {
    setSaved(setting);
    setForm(formOf(setting));
    setTested(null);
    setStale(false);
    setError(null);
  }

  async function run(kind: 'save' | 'test', work: () => Promise<void>) {
    if (working.current) return;
    working.current = true;
    setBusy(kind);
    setNotice(null);
    setError(null);
    try {
      await work();
    } catch (failure) {
      setError(messageOf(failure));
    } finally {
      working.current = false;
      setBusy(null);
    }
  }

  async function save() {
    try {
      const stored = await putBuildStore(saved.revision, form.kind === 'S3' ? valuesOf(form) : null);
      writeLive(client, buildStoreKey, stored);
      show(stored);
      setNotice('Build storage is saved.');
    } catch (failure) {
      if (!(failure instanceof StaleBuildStoreError)) throw failure;
      // The typed values stay. The next save is a decision made with the new setting on screen.
      const current = await getBuildStore();
      writeLive(client, buildStoreKey, current);
      setSaved(current);
      setStale(true);
    }
  }

  async function test() {
    setTested(null);
    setTested(await testBuildStore(valuesOf(form)));
  }

  const changed = isChanged(form, saved);
  return (
    <>
      <fieldset
        className="form-lock"
        style={{ display: 'grid', gap: 12, padding: 0 }}
        aria-label="Where finished builds are kept"
        disabled={busy !== null}
      >
        <BuildStoreFields form={form} saved={saved} change={change} />
      </fieldset>
      <p className="prov-sub">After a change, builds that wait already stay where they are.</p>
      {saved.retired > 0 && (
        <p className="prov-sub">Earlier S3 places that are kept with their keys: {saved.retired}.</p>
      )}
      {form.kind === 'S3' && changed && !tested?.ok && (
        <p className="prov-sub">These values have not passed a test. You can save them, but test them first.</p>
      )}
      {tested && (
        <div className={`modal-msg ${tested.ok ? 'modal-ok' : 'modal-error'}`} role="status">{testMessage(tested)}</div>
      )}
      {stale && (
        <div className="modal-msg modal-error" role="alert">
          Somebody else changed the build storage, so nothing was saved. It is now: {describe(saved)}. What you typed is
          still here. Save again to replace the setting, or{' '}
          <button type="button" className="btn-ghost sm" disabled={busy !== null} onClick={() => show(saved)}>
            show the saved one
          </button>
        </div>
      )}
      {notice && <div className="modal-msg modal-ok" role="status">{notice}</div>}
      {error && <p className="prov-error" role="alert">{error}</p>}
      <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginTop: 14 }}>
        {form.kind === 'S3' && (
          <button type="button" className="btn-ghost" disabled={busy !== null} onClick={() => void run('test', test)}>
            {busy === 'test' ? 'Testing…' : 'Test'}
          </button>
        )}
        <button type="button" className="btn" disabled={busy !== null || !changed}
          onClick={() => void run('save', save)}>
          {busy === 'save' ? 'Saving the storage…' : 'Save build storage'}
        </button>
      </div>
    </>
  );
}

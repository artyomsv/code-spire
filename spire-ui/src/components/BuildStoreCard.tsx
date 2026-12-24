import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { buildStoreKey, getBuildStore, type BuildStoreSetting } from '../buildStoreApi';
import BuildStoreFields from './BuildStoreFields';
import EarlierBuildStores from './EarlierBuildStores';
import { describe, isChanged, KEYS_UNREADABLE, saysKeysUnreadable, testMessage } from './buildStoreForm';
import { messageOf, useBuildStoreEditor, type EditorState } from './useBuildStoreEditor';

/** The form starts from a read made on this visit. The first one stays: a later read never replaces what is typed. */
function useFirstRead() {
  const read = useQuery({ queryKey: buildStoreKey, queryFn: getBuildStore });
  const fresh = read.isFetchedAfterMount && read.isSuccess ? read.data : undefined;
  const [first, setFirst] = useState<BuildStoreSetting | null>(null);
  useEffect(() => {
    if (fresh) setFirst((current) => current ?? fresh);
  }, [fresh]);
  return { first, error: read.error };
}

/**
 * Settings → General → Build storage. It saves on its own, apart from the form above it: a store can be tried before it
 * is saved, and its keys must not sit in a form that saves other things.
 */
export default function BuildStoreCard() {
  const { first, error } = useFirstRead();
  return (
    <div className="card">
      <div className="prov-head">
        <h2 className="prov-title">Build storage</h2>
      </div>
      <div style={{ padding: '4px 18px 18px' }}>
        <p className="prov-sub">
          Where a finished build is kept while it waits. With S3 chosen, a run worker on Kubernetes puts each build in the
          bucket and then frees its disk. The bucket has the only copy, so do not empty it while builds wait. A run worker on Docker
          does not use the bucket yet. Test runs in the orchestrator, so it does not show that a build can reach the store.
        </p>
        {first ? (
          <BuildStoreEditor initial={first} />
        ) : error ? (
          <p className="prov-error">{messageOf(error)}</p>
        ) : (
          <p className="prov-sub">Reading the build storage…</p>
        )}
      </div>
    </div>
  );
}

function BuildStoreEditor({ initial }: { initial: BuildStoreSetting }) {
  const { state, keyInputs, change, save, test, showSaved, deleted } = useBuildStoreEditor(initial);
  return (
    <>
      <fieldset
        className="form-lock"
        style={{ display: 'grid', gap: 12, padding: 0 }}
        aria-label="Where finished builds are kept"
        disabled={state.busy !== null}
      >
        <BuildStoreFields form={state.form} saved={state.saved} keyInputs={keyInputs} change={change} />
      </fieldset>
      <StatusNotes state={state} onShowSaved={showSaved} />
      <Actions state={state} onTest={test} onSave={save} />
      <EarlierBuildStores places={state.saved.earlier} busy={state.busy !== null} onDeleted={deleted} />
    </>
  );
}

function StatusNotes({ state, onShowSaved }: { state: EditorState; onShowSaved: () => void }) {
  const { saved, form, tested, notice, error } = state;
  return (
    <>
      <p className="prov-sub">After a change, builds that wait already stay where they are.</p>
      {form.kind === 'S3' && isChanged(form, saved) && !tested?.ok && (
        <p className="prov-sub">These values have not passed a test. You can save them, but test them first.</p>
      )}
      {tested && (
        <div className={`modal-msg ${tested.ok ? 'modal-ok' : 'modal-error'}`} role="status">{testMessage(tested)}</div>
      )}
      {state.stale && <StaleNote saved={saved} busy={state.busy !== null} onShowSaved={onShowSaved} />}
      {notice && <div className="modal-msg modal-ok" role="status">{notice}</div>}
      {error && !(error === KEYS_UNREADABLE && saysKeysUnreadable(form, saved)) && <p className="prov-error" role="alert">{error}</p>}
    </>
  );
}

interface StaleNoteProps {
  saved: BuildStoreSetting;
  busy: boolean;
  onShowSaved: () => void;
}

function StaleNote({ saved, busy, onShowSaved }: StaleNoteProps) {
  return (
    <div className="modal-msg modal-error" role="alert">
      Somebody else changed the build storage, so your values were not saved. It is now: {describe(saved)}. What you
      typed is still here. Save again to replace the setting, or{' '}
      <button type="button" className="btn-ghost sm" disabled={busy} onClick={onShowSaved}>
        show the saved one
      </button>
    </div>
  );
}

function Actions({ state, onTest, onSave }: { state: EditorState; onTest: () => void; onSave: () => void }) {
  const { saved, form, busy } = state;
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginTop: 14 }}>
      {form.kind === 'S3' && (
        <button type="button" className="btn-ghost" disabled={busy !== null} onClick={onTest}>
          {busy === 'test' ? 'Testing…' : 'Test'}
        </button>
      )}
      <button type="button" className="btn" disabled={busy !== null || !isChanged(form, saved)} onClick={onSave}>
        {busy === 'save' ? 'Saving the storage…' : 'Save build storage'}
      </button>
    </div>
  );
}

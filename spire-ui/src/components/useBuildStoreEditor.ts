import { useRef, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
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
import type { KeyInputs } from './BuildStoreKeyFields';
import { formOf, valuesOf, type BuildStoreForm, type TypedKeys } from './buildStoreForm';

export const messageOf = (failure: unknown) => (failure instanceof Error ? failure.message : String(failure));

/** What the card shows. It holds no key: those stay in their inputs. */
export interface EditorState {
  saved: BuildStoreSetting;
  form: BuildStoreForm;
  busy: 'save' | 'test' | null;
  /** What a test found. It speaks only about the values, the keys and the saved setting it was made with. */
  tested: BuildStoreTestResult | null;
  notice: string | null;
  error: string | null;
  /** Whether somebody else saved while this form was open. */
  stale: boolean;
}

function showing(saved: BuildStoreSetting): EditorState {
  return { saved, form: formOf(saved), busy: null, tested: null, notice: null, error: null, stale: false };
}

function edited(state: EditorState, changed: Partial<BuildStoreForm>): EditorState {
  // Another kind removes the key inputs, or brings new ones, so nothing is typed there.
  const keys = changed.kind ? { keysTyped: false, replacing: false } : {};
  return { ...state, form: { ...state.form, ...changed, ...keys }, tested: null, notice: null, error: null };
}

function useKeyInputs() {
  const accessKey = useRef<HTMLInputElement>(null);
  const secretKey = useRef<HTMLInputElement>(null);
  const read = (): TypedKeys => ({
    accessKey: accessKey.current?.value ?? '',
    secretKey: secretKey.current?.value ?? '',
  });
  const clear = () => {
    for (const input of [accessKey.current, secretKey.current]) if (input) input.value = '';
  };
  return { inputs: { accessKey, secretKey } satisfies KeyInputs, read, clear };
}

/** What is typed stays. The next save is a decision made with the new setting on screen, and needs a new test. */
async function afterFailure(client: QueryClient, failure: unknown): Promise<Partial<EditorState>> {
  if (!(failure instanceof StaleBuildStoreError)) return { error: messageOf(failure) };
  try {
    const current = await getBuildStore();
    writeLive(client, buildStoreKey, current);
    return { saved: current, stale: true, tested: null };
  } catch (unread) {
    return { error: messageOf(unread), tested: null };
  }
}

/** The state of the build storage form, and its two requests. */
export function useBuildStoreEditor(initial: BuildStoreSetting) {
  const client = useQueryClient();
  const keys = useKeyInputs();
  const [state, setState] = useState(() => showing(initial));
  const { saved, form } = state;

  async function run(busy: 'save' | 'test', work: () => Promise<Partial<EditorState>>) {
    setState(current => ({ ...current, busy, notice: null, error: null }));
    const found = await work().catch((failure: unknown) => afterFailure(client, failure));
    setState(current => ({ ...current, ...found, busy: null }));
  }

  function show(setting: BuildStoreSetting): EditorState {
    keys.clear();
    return showing(setting);
  }

  async function save(): Promise<Partial<EditorState>> {
    const stored = await putBuildStore(saved.revision, form.kind === 'S3' ? valuesOf(form, keys.read()) : null);
    writeLive(client, buildStoreKey, stored);
    return { ...show(stored), notice: 'Build storage is saved.' };
  }

  async function test(): Promise<Partial<EditorState>> {
    setState(current => ({ ...current, tested: null }));
    return { tested: await testBuildStore(saved.revision, valuesOf(form, keys.read())) };
  }

  /**
   * What is typed stays. A test spoke about keys that may be deleted now, so it does not count any more. The delete is one
   * change. If the setting is further on than that, somebody else changed it too.
   */
  function deleted(left: BuildStoreSetting) {
    writeLive(client, buildStoreKey, left);
    setState(current => ({ ...current, saved: left, tested: null, notice: 'The S3 place is deleted.', error: null,
      stale: current.stale || left.revision !== current.saved.revision + 1 }));
  }

  return {
    state,
    deleted,
    keyInputs: keys.inputs,
    change: (changed: Partial<BuildStoreForm>) => setState(current => edited(current, changed)),
    save: () => void run('save', save),
    test: () => void run('test', test),
    showSaved: () => setState(show(saved)),
  };
}

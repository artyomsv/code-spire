import { useEffect, useRef, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { invalidateLive } from '../../liveCache';
import {
  addImageRegistry,
  changeImageRegistry,
  imageRegistriesKey,
  readRegistriesAgain,
  RegistryRefusedError,
  testImageRegistry,
  type ImageRegistry,
  type RegistryTestResult,
  type RegistryValues,
} from './imageRegistriesApi';
import { isBlank } from './javaText';
import { useFocusAfterWork } from './useFocusAfterWork';
import { duplicateEditText, missingIn, refusalText, refusedField, type RegistryField, type RegistryPlace } from './registryWords';

export type FormTask = 'save' | 'test';

/** What the form shows. It does not hold the secret: that stays in its input. */
export interface RegistryFormState {
  /** The registry as it was read, null for a new one. */
  saved: ImageRegistry | null;
  typed: RegistryPlace;
  isSecretTyped: boolean;
  /** What a test found. It speaks only about the values that it was made with. */
  tested: RegistryTestResult | null;
  error: string | null;
  /** The field that the error is about. */
  wrong: RegistryField | null;
  /** Whether somebody else changed the registry while this form was open. */
  isStale: boolean;
}

export interface RegistryFormOptions {
  /** Null adds a registry. */
  initial: ImageRegistry | null;
  /** What the page works on, in this form or in the list. */
  isBusy: boolean;
  onTask: (task: FormTask | null) => void;
  /** The work is over when the list that shows the change was read. */
  onSaved: () => Promise<void>;
}

const NOTHING_SAID = { tested: null, error: null, wrong: null } as const;

function opened(saved: ImageRegistry | null): RegistryFormState {
  const typed = { address: saved?.address ?? '', path: saved?.path ?? '', username: saved?.username ?? '' };
  return { saved, typed, isSecretTyped: false, isStale: false, ...NOTHING_SAID };
}

const messageOf = (failure: unknown) => (failure instanceof Error ? failure.message : String(failure));

function refused(reason: string): Partial<RegistryFormState> {
  return { error: refusalText(reason), wrong: refusedField(reason) };
}

/** What is typed stays. The next save is a decision made with the new values on screen. */
async function readAgain(client: QueryClient, id: string): Promise<Partial<RegistryFormState>> {
  try {
    const current = (await readRegistriesAgain(client)).find(row => row.id === id);
    return current ? { saved: current, isStale: true } : refused('registry_unknown');
  } catch (unread) {
    return { error: `${refusalText('registry_changed')} ${messageOf(unread)}` };
  }
}

async function afterFailure(client: QueryClient, { saved, typed }: RegistryFormState, failure: unknown): Promise<Partial<RegistryFormState>> {
  if (!(failure instanceof RegistryRefusedError)) return { error: messageOf(failure) };
  if (failure.reason === 'registry_changed' && saved) return readAgain(client, saved.id);
  // Both say that the list on this page is old.
  if (failure.reason === 'registry_unknown' || failure.reason === 'registry_exists') void invalidateLive(client, imageRegistriesKey);
  if (saved && failure.reason === 'registry_exists') {
    return { error: duplicateEditText(typed, saved), wrong: refusedField(failure.reason) };
  }
  return refused(failure.reason);
}

/** The inputs, to read the secret at the moment it is sent and to put the keyboard on the field that is wrong. */
function useInputs() {
  const address = useRef<HTMLInputElement>(null);
  const path = useRef<HTMLInputElement>(null);
  const username = useRef<HTMLInputElement>(null);
  const secret = useRef<HTMLInputElement>(null);
  return { address, path, username, secret };
}

export type RegistryInputs = ReturnType<typeof useInputs>;

/** The state of the registry form, and its two requests. */
export function useRegistryForm({ initial, isBusy, onTask, onSaved }: RegistryFormOptions) {
  const client = useQueryClient();
  const inputs = useInputs();
  const [state, setState] = useState(() => opened(initial));
  const { saved, typed } = state;
  const focusLater = useFocusAfterWork(isBusy);

  // An edit was asked for in the list, so the keyboard goes to the form that it opened.
  useEffect(() => {
    if (initial) inputs.address.current?.focus();
    // Only when the form opens.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const values = (): RegistryValues => ({ ...typed, secret: inputs.secret.current?.value ?? '' });

  async function run(task: FormTask, pressed: HTMLElement, work: () => Promise<Partial<RegistryFormState>>) {
    const missing = missingIn(typed, saved, state.isSecretTyped);
    if (missing) {
      setState(current => ({ ...current, ...NOTHING_SAID, ...refused(missing) }));
      const field = refusedField(missing);
      if (field) inputs[field].current?.focus();
      return;
    }
    onTask(task);
    setState(current => ({ ...current, ...NOTHING_SAID }));
    const found = await work().catch((failure: unknown) => afterFailure(client, state, failure));
    focusLater(pressed, found.wrong ? inputs[found.wrong].current : pressed);
    setState(current => ({ ...current, ...found }));
    onTask(null);
  }

  async function save(): Promise<Partial<RegistryFormState>> {
    await (saved ? changeImageRegistry(saved.id, saved.revision, values()) : addImageRegistry(values()));
    await onSaved();
    return {};
  }

  return {
    state,
    inputs,
    change: (changed: Partial<RegistryPlace>) =>
      setState(current => ({ ...current, ...NOTHING_SAID, typed: { ...current.typed, ...changed } })),
    typeSecret: (secret: string) => {
      // Before the update: React keeps an updater for a while, and one that needs the text would keep the secret with it.
      const isSecretTyped = !isBlank(secret);
      setState(current => ({ ...current, ...NOTHING_SAID, isSecretTyped }));
    },
    save: (pressed: HTMLElement) => void run('save', pressed, save),
    test: (pressed: HTMLElement) => void run('test', pressed, async () => ({ tested: await testImageRegistry(saved?.id ?? null, values()) })),
  };
}

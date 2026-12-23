import { throwResponse } from './api';
import { apiFetch } from './auth';

// Build storage (Settings -> General): where finished builds are kept while they wait. A key is only ever sent, never
// received: the server answers with the last characters of the access key and with whether a pair is saved.

export type BuildStoreKind = 'DISK' | 'S3';

/** The setting as the server shows it. The fields of a store are null while builds are kept on disk. */
export interface BuildStoreSetting {
  kind: BuildStoreKind;
  endpoint: string | null;
  region: string | null;
  bucket: string | null;
  path: string | null;
  pathStyle: boolean | null;
  /** The last four characters of the access key; null when it is short or cannot be read. */
  accessKeyEnd: string | null;
  /** Whether the saved keys can be used. */
  secretSet: boolean;
  /** Goes back with a save. The server refuses a save of values that somebody else changed since. */
  revision: number;
  /** How many earlier places the server keeps with their keys. */
  retired: number;
}

/** A store as the form sends it. Two empty keys mean the saved ones. */
export interface BuildStoreValues {
  endpoint: string;
  region: string;
  bucket: string;
  path: string;
  pathStyle: boolean;
  accessKey: string;
  secretKey: string;
}

/** `cause` is one of the server's names for a failure, null when the test passed. */
export interface BuildStoreTestResult {
  ok: boolean;
  cause: string | null;
}

/** Somebody saved the setting after it was read here. */
export class StaleBuildStoreError extends Error {}

export const buildStoreKey = ['build-store'] as const;

const PATH = '/api/settings/build-store';
const CONFLICT = 409;

function send(path: string, method: string, body: unknown): Promise<Response> {
  return apiFetch(path, { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
}

export async function getBuildStore(): Promise<BuildStoreSetting> {
  const res = await apiFetch(PATH);
  if (!res.ok) return throwResponse(res, 'Failed to load the build storage');
  return res.json();
}

/** Saves the setting: a store, or disk for `null`. */
export async function putBuildStore(revision: number, store: BuildStoreValues | null): Promise<BuildStoreSetting> {
  const res = await send(PATH, 'PUT', store ? { kind: 'S3', revision, ...store } : { kind: 'DISK', revision });
  if (res.status === CONFLICT) throw new StaleBuildStoreError('The build storage was changed by somebody else');
  if (!res.ok) return throwResponse(res, 'Failed to save the build storage');
  return res.json();
}

export async function testBuildStore(store: BuildStoreValues): Promise<BuildStoreTestResult> {
  const res = await send(`${PATH}/test`, 'POST', { kind: 'S3', ...store });
  if (!res.ok) return throwResponse(res, 'Failed to test the build storage');
  return res.json();
}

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
  /** Whether the saved keys can be read. */
  secretSet: boolean;
  /** Goes back with a save. The server refuses a save of values that somebody else changed since. */
  revision: number;
  /** The places that were selected before. The server keeps them with their keys. */
  earlier: EarlierPlace[];
}

/** A place that has saved keys, as far as a page may know them. */
export interface SavedPlace {
  endpoint: string;
  bucket: string;
  path: string;
  pathStyle: boolean;
  accessKeyEnd: string | null;
  secretSet: boolean;
}

/** A place that was selected before. */
export interface EarlierPlace extends SavedPlace {
  id: string;
  /** Builds of work items that have not ended. The server refuses to delete the place while there is one. */
  waitingBuilds: number;
  /** When the newest build that was ever kept there finished; null when there was none. */
  newestKeptAt: string | null;
  /** When the last run ended that may have left an object there, recorded or not; null when there was none. */
  newestSentAt: string | null;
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
const CHANGED = 'The build storage was changed by somebody else';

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
  if (res.status === CONFLICT) throw new StaleBuildStoreError(CHANGED);
  if (!res.ok) return throwResponse(res, 'Failed to save the build storage');
  return res.json();
}

/** Deletes an earlier place and its saved keys. The server's own sentence says why it refuses. */
export async function deleteBuildStore(id: string): Promise<BuildStoreSetting> {
  const res = await apiFetch(`${PATH}/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) return throwResponse(res, 'Failed to delete the S3 place');
  return res.json();
}

/** Tries a store. The revision says which saved keys were on the page; the server refuses to use newer ones. */
export async function testBuildStore(revision: number, store: BuildStoreValues): Promise<BuildStoreTestResult> {
  const res = await send(`${PATH}/test`, 'POST', { kind: 'S3', revision, ...store });
  if (res.status === CONFLICT) throw new StaleBuildStoreError(CHANGED);
  if (!res.ok) return throwResponse(res, 'Failed to test the build storage');
  return res.json();
}

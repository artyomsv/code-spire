import type {
  BuildStoreKind,
  BuildStoreSetting,
  BuildStoreTestResult,
  BuildStoreValues,
  SavedPlace,
} from '../buildStoreApi';

/** Two keys as they were typed. They stay in their inputs and are read only for a request. */
export type TypedKeys = Pick<BuildStoreValues, 'accessKey' | 'secretKey'>;

/** What is on the screen, without the keys. */
export interface BuildStoreForm {
  kind: BuildStoreKind;
  endpoint: string;
  region: string;
  bucket: string;
  path: string;
  /** Null until somebody chooses: the address decides then ({@link usesPathStyle}). */
  pathStyle: boolean | null;
  /** Whether there is something in one of the key inputs. */
  keysTyped: boolean;
  /** Whether the saved keys are being replaced. */
  replacing: boolean;
}

/** The saved setting as a form. Never with a key: the server does not send one. */
export function formOf(saved: BuildStoreSetting): BuildStoreForm {
  return {
    kind: saved.kind,
    endpoint: saved.endpoint ?? '',
    region: saved.region ?? '',
    bucket: saved.bucket ?? '',
    path: saved.path ?? '',
    pathStyle: saved.pathStyle,
    keysTyped: false,
    replacing: false,
  };
}

/** AWS wants the bucket in the host name. Most other stores want it in the path. */
export function usesPathStyle(form: BuildStoreForm): boolean {
  return form.pathStyle ?? !/\.amazonaws\.com(\.cn)?(:\d+)?\/*$/i.test(form.endpoint.trim());
}

export function valuesOf(form: BuildStoreForm, keys: TypedKeys): BuildStoreValues {
  const { endpoint, region, bucket, path } = form;
  return { endpoint, region, bucket, path, pathStyle: usesPathStyle(form), ...keys };
}

/** Whether a save would change something. While disk is chosen, what is typed for a store does not count. */
export function isChanged(form: BuildStoreForm, saved: BuildStoreSetting): boolean {
  if (form.kind !== saved.kind) return true;
  if (form.kind === 'DISK') return false;
  const before = formOf(saved);
  return form.keysTyped || usesPathStyle(form) !== usesPathStyle(before)
    || (['endpoint', 'region', 'bucket', 'path'] as const).some(field => form[field].trim() !== before[field]);
}

const withoutSlashAtTheEnd = (text: string) => text.trim().replace(/\/+$/, '');

/** The address as the server saves it: small letters, no usual port, no slash at the end. */
function normalEndpoint(typed: string): string {
  try {
    const { protocol, host, pathname } = new URL(typed.trim());
    return withoutSlashAtTheEnd(`${protocol}//${host}${pathname}`);
  } catch {
    return typed.trim();
  }
}

/** The selected place, or null for disk. */
function selectedPlace(saved: BuildStoreSetting): SavedPlace | null {
  const { endpoint, bucket, path, pathStyle, accessKeyEnd, secretSet } = saved;
  if (endpoint === null || bucket === null || path === null || pathStyle === null) return null;
  return { endpoint, bucket, path, pathStyle, accessKeyEnd, secretSet };
}

/**
 * The place whose saved keys the server uses while the key fields are empty, or null when it needs new ones. The same rule
 * as on the server: a known place has its own keys, another path takes those of the selected place, and keys that were
 * saved for another address, bucket or path style are not used.
 */
export function savedKeysFor(form: BuildStoreForm, saved: BuildStoreSetting): SavedPlace | null {
  const endpoint = normalEndpoint(form.endpoint);
  const inBucket = (place: SavedPlace) => place.endpoint === endpoint && place.bucket === form.bucket.trim();
  const selected = selectedPlace(saved);
  const places = (selected ? [selected, ...saved.earlier] : saved.earlier).filter(inBucket);
  const known = places.find(place => place.path === withoutSlashAtTheEnd(form.path));
  const source = known ?? (selected && inBucket(selected) ? selected : null);
  return source?.pathStyle === usesPathStyle(form) ? source : null;
}

/** Key fields are shown when there are no saved keys to use, and when somebody wants to replace those. */
export function hidesKeyFields(form: BuildStoreForm, usable: SavedPlace | null): boolean {
  return usable !== null && usable.secretSet && !form.replacing && !form.keysTyped;
}

export const KEYS_UNREADABLE = 'The saved keys cannot be read. Enter both keys again.';

/** Whether the key fields say so already. The server says the same sentence when such a store is tested. */
export function saysKeysUnreadable(form: BuildStoreForm, saved: BuildStoreSetting): boolean {
  return form.kind === 'S3' && savedKeysFor(form, saved)?.secretSet === false;
}

export function isPlainHttp(form: BuildStoreForm): boolean {
  return /^http:\/\//i.test(form.endpoint.trim());
}

const CAUSES: Record<string, string> = {
  unreachable: 'The store did not answer. Check the address and the port, and that this server may reach it.',
  tls: 'The secure connection failed. Check the certificate of the store, and that the address starts with the right http:// or https://.',
  access_denied: 'The store refused the keys. Check both keys, and that they may write, read and delete under this path.',
  no_such_bucket: 'The store has no bucket with this name.',
  region_mismatch: 'The bucket is in another region. Enter the region of the bucket.',
  cannot_tell_missing: 'The store does not say when an object is missing. Give the key the right to list this bucket.',
  address_refused: 'This address is not allowed. It must not be a loopback, link-local or unspecified address, and http:// needs a private one.',
};

/** What a test found, in words. The server names a cause and never sends the text of the store. */
export function testMessage(result: BuildStoreTestResult): string {
  if (result.ok) return 'The test passed: the store wrote, read and deleted a small file.';
  return CAUSES[result.cause ?? ''] ?? 'The test failed. The store gave an answer that was not expected.';
}

/** The saved setting in one short sentence, for an admin whose save came too late. */
export function describe(saved: BuildStoreSetting): string {
  if (saved.kind === 'DISK') return 'disk';
  return `S3, bucket ${saved.bucket}${saved.path ? `, path ${saved.path}` : ''} at ${saved.endpoint}`;
}

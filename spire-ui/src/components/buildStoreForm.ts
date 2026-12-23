import type { BuildStoreKind, BuildStoreSetting, BuildStoreTestResult, BuildStoreValues } from '../buildStoreApi';

/** What is on the screen. The keys live only here, and only until they are saved. */
export interface BuildStoreForm {
  kind: BuildStoreKind;
  endpoint: string;
  region: string;
  bucket: string;
  path: string;
  /** Null until somebody chooses: the address decides then ({@link usesPathStyle}). */
  pathStyle: boolean | null;
  accessKey: string;
  secretKey: string;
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
    accessKey: '',
    secretKey: '',
    replacing: false,
  };
}

/** AWS wants the bucket in the host name. Most other stores want it in the path. */
export function usesPathStyle(form: BuildStoreForm): boolean {
  return form.pathStyle ?? !/\.amazonaws\.com(\.cn)?(:\d+)?\/*$/i.test(form.endpoint.trim());
}

export function valuesOf(form: BuildStoreForm): BuildStoreValues {
  const { endpoint, region, bucket, path, accessKey, secretKey } = form;
  return { endpoint, region, bucket, path, pathStyle: usesPathStyle(form), accessKey, secretKey };
}

/** Whether a save would change something. While disk is chosen, what is typed for a store does not count. */
export function isChanged(form: BuildStoreForm, saved: BuildStoreSetting): boolean {
  if (form.kind !== saved.kind) return true;
  if (form.kind === 'DISK') return false;
  const before = formOf(saved);
  return form.accessKey !== '' || form.secretKey !== '' || usesPathStyle(form) !== usesPathStyle(before)
    || (['endpoint', 'region', 'bucket', 'path'] as const).some(field => form[field].trim() !== before[field]);
}

/** Saved keys are used only at the address and the bucket they were saved for, so another one asks for new keys. */
export function hidesKeyFields(form: BuildStoreForm, saved: BuildStoreSetting): boolean {
  return saved.secretSet && !form.replacing && form.accessKey === '' && form.secretKey === ''
    && form.endpoint.trim() === saved.endpoint && form.bucket.trim() === saved.bucket;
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
  address_refused: 'This address is not allowed. It must not lead to this server itself, and http:// needs a private address.',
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

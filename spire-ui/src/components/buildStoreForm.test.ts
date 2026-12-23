import { describe as group, expect, it } from 'vitest';
import type { BuildStoreSetting } from '../buildStoreApi';
import { describe, formOf, hidesKeyFields, isChanged, isPlainHttp, testMessage, usesPathStyle } from './buildStoreForm';

const ON_DISK: BuildStoreSetting = {
  kind: 'DISK', endpoint: null, region: null, bucket: null, path: null, pathStyle: null, accessKeyEnd: null,
  secretSet: false, revision: 1, retired: 0,
};
const ON_S3: BuildStoreSetting = {
  kind: 'S3', endpoint: 'https://s3.example.com', region: 'us-east-1', bucket: 'test-bucket', path: 'builds',
  pathStyle: true, accessKeyEnd: 'WXYZ', secretSet: true, revision: 2, retired: 0,
};
const s3 = (changed = {}) => ({ ...formOf(ON_S3), ...changed });

group('path-style address', () => {
  it.each([
    ['https://s3.example.com', true],
    ['', true],
    ['https://amazonaws.com.example.com', true],
    ['https://s3.eu-north-1.amazonaws.com', false],
    ['https://s3.eu-north-1.AMAZONAWS.com:443/', false],
    ['https://s3.cn-north-1.amazonaws.com.cn', false],
  ])('for %s is %s until somebody chooses', (endpoint, expected) => {
    expect(usesPathStyle(s3({ endpoint, pathStyle: null }))).toBe(expected);
    expect(usesPathStyle(s3({ endpoint, pathStyle: !expected }))).toBe(!expected);
  });
});

group('what counts as a change', () => {
  it('is nothing for the saved values, with or without spaces around them', () => {
    expect(isChanged(formOf(ON_DISK), ON_DISK)).toBe(false);
    expect(isChanged(formOf(ON_S3), ON_S3)).toBe(false);
    expect(isChanged(s3({ bucket: ' test-bucket ' }), ON_S3)).toBe(false);
  });

  it.each([
    { kind: 'DISK' }, { endpoint: 'https://other.example.com' }, { region: 'eu-north-1' }, { bucket: 'test-other' },
    { path: '' }, { pathStyle: false }, { accessKey: 'TEST-a' }, { secretKey: 'TEST-s' },
  ])('is %o', changed => expect(isChanged(s3(changed), ON_S3)).toBe(true));

  it('is not what was typed for a store while disk is chosen and saved', () => {
    expect(isChanged({ ...formOf(ON_DISK), bucket: 'test-bucket' }, ON_DISK)).toBe(false);
  });
});

it('shows the key fields for another address or bucket, for a typed key, and when no key can be used', () => {
  expect(hidesKeyFields(s3(), ON_S3)).toBe(true);
  expect(hidesKeyFields(s3({ path: 'other' }), ON_S3)).toBe(true);
  for (const changed of [{ endpoint: 'https://other.example.com' }, { bucket: 'test-other' }, { replacing: true },
    { accessKey: 'TEST-a' }, { secretKey: 'TEST-s' }]) {
    expect(hidesKeyFields(s3(changed), ON_S3), JSON.stringify(changed)).toBe(false);
  }
  expect(hidesKeyFields(s3(), { ...ON_S3, secretSet: false })).toBe(false);
});

it('tells http from https', () => {
  expect(isPlainHttp(s3({ endpoint: ' HTTP://10.0.0.7' }))).toBe(true);
  expect(isPlainHttp(s3())).toBe(false);
});

it('has words for every cause, and one sentence for a cause it does not know', () => {
  const unknown = testMessage({ ok: false, cause: 'other' });
  const known = ['unreachable', 'tls', 'access_denied', 'no_such_bucket', 'region_mismatch', 'cannot_tell_missing',
    'address_refused'].map(cause => testMessage({ ok: false, cause }));
  expect(new Set([...known, unknown]).size).toBe(8);
  expect(testMessage({ ok: false, cause: 'new_cause' })).toBe(unknown);
  expect(testMessage({ ok: true, cause: null })).toContain('passed');
});

it('names a setting in one sentence', () => {
  expect(describe(ON_DISK)).toBe('disk');
  expect(describe(ON_S3)).toBe('S3, bucket test-bucket, path builds at https://s3.example.com');
  expect(describe({ ...ON_S3, path: '' })).toBe('S3, bucket test-bucket at https://s3.example.com');
});

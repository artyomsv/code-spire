import { describe as group, expect, it } from 'vitest';
import type { BuildStoreSetting, EarlierPlace } from '../buildStoreApi';
import {
  describe, formOf, hidesKeyFields, isChanged, isPlainHttp, savedKeysFor, testMessage, usesPathStyle, valuesOf,
} from './buildStoreForm';

const ON_DISK: BuildStoreSetting = {
  kind: 'DISK', endpoint: null, region: null, bucket: null, path: null, pathStyle: null, accessKeyEnd: null,
  secretSet: false, revision: 1, earlier: [],
};
const ON_S3: BuildStoreSetting = {
  kind: 'S3', endpoint: 'https://s3.example.com', region: 'us-east-1', bucket: 'test-bucket', path: 'builds',
  pathStyle: true, accessKeyEnd: 'WXYZ', secretSet: true, revision: 2, earlier: [],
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
    { path: '' }, { pathStyle: false }, { keysTyped: true },
  ])('is %o', changed => expect(isChanged(s3(changed), ON_S3)).toBe(true));

  it('is not what was typed for a store while disk is chosen and saved', () => {
    expect(isChanged({ ...formOf(ON_DISK), bucket: 'test-bucket' }, ON_DISK)).toBe(false);
  });
});

group('the saved keys that the server would use', () => {
  const EARLIER: EarlierPlace = {
    id: '00000000-0000-0000-0000-000000000001', waitingBuilds: 0, newestKeptAt: null, newestSentAt: null,
    endpoint: 'https://s3.example.com', bucket: 'test-bucket', path: 'old', pathStyle: true, accessKeyEnd: 'AAAA',
    secretSet: true,
  };
  const end = (changed = {}, saved = { ...ON_S3, earlier: [EARLIER] }) =>
    savedKeysFor({ ...formOf(saved), ...changed }, saved)?.accessKeyEnd;

  it('are those of the selected place, also for a path that was never saved', () => {
    expect(end()).toBe('WXYZ');
    expect(end({ path: 'new' })).toBe('WXYZ');
    expect(end({ region: 'eu-north-1' })).toBe('WXYZ');
  });

  it('are the own ones of a path that was saved before', () => {
    expect(end({ path: 'old' })).toBe('AAAA');
    expect(end({ path: ' old/ ' })).toBe('AAAA');
  });

  it('are found for an address that is written in another way', () => {
    expect(end({ endpoint: ' HTTPS://S3.Example.com:443/ ', bucket: ' test-bucket ' })).toBe('WXYZ');
  });

  it.each([
    { endpoint: 'https://other.example.com' }, { endpoint: 'http://s3.example.com' }, { endpoint: 'no address' },
    { bucket: 'test-other' }, { pathStyle: false }, { path: 'old', pathStyle: false },
  ])('are none for %o', changed => expect(end(changed)).toBeUndefined());

  it('are not those of the selected place for a known path with another path style', () => {
    expect(end({ path: 'old' }, { ...ON_S3, earlier: [{ ...EARLIER, pathStyle: false }] })).toBeUndefined();
  });

  it('are only those of a known place while disk is selected', () => {
    const typed = { ...formOf(ON_S3), path: 'old' };
    const onDisk = { ...ON_DISK, earlier: [EARLIER] };
    expect(savedKeysFor(typed, onDisk)?.accessKeyEnd).toBe('AAAA');
    expect(savedKeysFor({ ...typed, path: 'new' }, onDisk)).toBeNull();
  });
});

it('shows the key fields without usable keys, for a typed key and on request', () => {
  const usable = savedKeysFor(s3(), ON_S3);
  expect(hidesKeyFields(s3(), usable)).toBe(true);
  expect(hidesKeyFields(s3(), null)).toBe(false);
  expect(hidesKeyFields(s3({ replacing: true }), usable)).toBe(false);
  expect(hidesKeyFields(s3({ keysTyped: true }), usable)).toBe(false);
  expect(hidesKeyFields(s3(), savedKeysFor(s3(), { ...ON_S3, secretSet: false }))).toBe(false);
});

it('sends the typed keys beside the place, and nothing that only the page needs', () => {
  expect(valuesOf(s3(), { accessKey: 'TEST-a', secretKey: 'TEST-s' })).toEqual({
    endpoint: 'https://s3.example.com', region: 'us-east-1', bucket: 'test-bucket', path: 'builds', pathStyle: true,
    accessKey: 'TEST-a', secretKey: 'TEST-s',
  });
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

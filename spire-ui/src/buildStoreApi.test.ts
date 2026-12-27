import { expect, it, vi } from 'vitest';
import * as auth from './auth';
import { deleteBuildStore, putBuildStore, StaleBuildStoreError, testBuildStore } from './buildStoreApi';

const VALUES = {
  endpoint: 'https://s3.example.com', region: '', bucket: 'test-bucket', path: '', pathStyle: true, accessKey: '',
  secretKey: '',
};

function answering(status: number, body: string) {
  return vi.spyOn(auth, 'apiFetch').mockResolvedValue(new Response(body, { status }));
}

it('sends disk without any store field', async () => {
  const fetch = answering(200, '{}');
  await putBuildStore(7, null);
  expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({ kind: 'DISK', revision: 7 });
});

it('sends a store with the revision that was read', async () => {
  const fetch = answering(200, '{}');
  await putBuildStore(7, VALUES);
  expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({ kind: 'S3', revision: 7, ...VALUES });
});

it('deletes a place by its id and shows the reason of a refusal', async () => {
  const fetch = answering(200, '{}');
  await deleteBuildStore('TEST-id');
  expect(fetch).toHaveBeenCalledWith('/api/settings/build-store/TEST-id', { method: 'DELETE' });
  answering(409, 'This build store is selected.');
  await expect(deleteBuildStore('TEST-id')).rejects.toThrow('This build store is selected.');
});

it('tells a save or a test that came too late from any other refusal', async () => {
  answering(409, 'late');
  await expect(putBuildStore(7, null)).rejects.toBeInstanceOf(StaleBuildStoreError);
  answering(409, 'late');
  await expect(testBuildStore(7, VALUES)).rejects.toBeInstanceOf(StaleBuildStoreError);
  answering(400, 'The bucket name is wrong.');
  const refused = await putBuildStore(7, VALUES).catch((failure: unknown) => failure);
  expect(refused).not.toBeInstanceOf(StaleBuildStoreError);
  expect((refused as Error).message).toBe('The bucket name is wrong.');
});

it('sends a test to its own address, with the revision that was read', async () => {
  const fetch = answering(200, '{"ok":false,"cause":"tls"}');
  expect(await testBuildStore(7, VALUES)).toEqual({ ok: false, cause: 'tls' });
  expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({ kind: 'S3', revision: 7, ...VALUES });
  expect(fetch.mock.calls[0][0]).toBe('/api/settings/build-store/test');
});

import { expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import {
  addImageRegistry, changeImageRegistry, deleteImageRegistry, listImageRegistries, RegistryRefusedError, selectImageRegistry,
  testImageRegistry,
} from './imageRegistriesApi';

const PATH = '/api/settings/image-registries';
const VALUES = { address: 'registry.example.com', path: '', username: 'TEST-robot', secret: '' };

function answering(status: number, body: string) {
  return vi.spyOn(auth, 'apiFetch').mockImplementation(async () => new Response(body, { status }));
}
const bodyOf = (init?: RequestInit) => JSON.parse(String(init?.body));

it('sends an edit with the revision that was read', async () => {
  const fetch = answering(200, '[]');
  await changeImageRegistry('TEST-1', 7, VALUES);
  expect(fetch.mock.calls[0][0]).toBe(`${PATH}/TEST-1`);
  expect(fetch.mock.calls[0][1]?.method).toBe('PUT');
  expect(bodyOf(fetch.mock.calls[0][1])).toEqual({ ...VALUES, revision: 7 });
});

it('selects by the id alone, and deletes with the revision that was shown', async () => {
  const fetch = answering(200, '[]');
  await selectImageRegistry('TEST-1');
  await deleteImageRegistry('TEST-1', 7);
  expect(fetch).toHaveBeenNthCalledWith(1, `${PATH}/TEST-1/selected`, { method: 'PUT' });
  expect(fetch).toHaveBeenNthCalledWith(2, `${PATH}/TEST-1?revision=7`, { method: 'DELETE' });
});

it('names the saved registry in a test only when there is one', async () => {
  const fetch = answering(200, '{"ok":false,"cause":"refused_login"}');
  expect(await testImageRegistry('TEST-1', VALUES)).toEqual({ ok: false, cause: 'refused_login' });
  await testImageRegistry(null, VALUES);
  expect(fetch.mock.calls[0][0]).toBe(`${PATH}/test`);
  expect(bodyOf(fetch.mock.calls[0][1])).toEqual({ ...VALUES, id: 'TEST-1' });
  expect(bodyOf(fetch.mock.calls[1][1])).toEqual(VALUES);
});

it('turns the reason of a refusal into its sentence', async () => {
  answering(409, '{"reason":"registry_exists"}');
  const refused = await addImageRegistry(VALUES).catch((failure: unknown) => failure);
  expect(refused).toBeInstanceOf(RegistryRefusedError);
  expect((refused as RegistryRefusedError).reason).toBe('registry_exists');
  expect((refused as Error).message).toMatch(/is saved already/);
});

it('gives any other failure its status and no page of markup', async () => {
  answering(502, '<html>TEST</html>');
  const failed = await listImageRegistries().catch((failure: unknown) => failure);
  expect(failed).not.toBeInstanceOf(RegistryRefusedError);
  expect((failed as Error).message).toBe('Failed to load the image registries (502)');
});

it('does not take an answer that is no list for an empty one', async () => {
  answering(200, '{}');
  await expect(listImageRegistries()).rejects.toThrow('the answer is not a list');
});

import { afterEach, describe, expect, it, vi } from 'vitest';
import { addProviderKey, checkProviderKey, fetchProviderKeys, updateProviderKey, type KeyInput } from './aiProvidersApi';
import { providerKey } from '../../test/providerKeyFixtures';

const input: KeyInput = { label: 'TEST-key', apiKey: null, baseUrl: null, budgetMillicents: 1000, budgetResetDay: 1 };

function answer(body: unknown, status = 200) {
  const text = typeof body === 'string' ? body : JSON.stringify(body);
  const fetchMock = vi.fn(async (_url: string, _init?: RequestInit) => new Response(text, { status }));
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => vi.unstubAllGlobals());

describe('the provider keys API', () => {
  it('reads the keys of one provider', async () => {
    const fetchMock = answer([providerKey()]);
    expect(await fetchProviderKeys('TEST/provider')).toEqual([providerKey()]);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/llm-providers/TEST%2Fprovider/keys');
  });

  it.each([
    ['POST', '/api/llm-providers/TEST-p/keys', () => addProviderKey('TEST-p', input)],
    ['PUT', '/api/llm-providers/TEST-p/keys/TEST-k', () => updateProviderKey('TEST-p', 'TEST-k', input)],
  ])('sends the key with %s to %s', async (method, url, send) => {
    const fetchMock = answer(providerKey());
    await send();
    const [calledUrl, init] = fetchMock.mock.calls[0];
    expect(calledUrl).toBe(url);
    expect(init?.method).toBe(method);
    expect(JSON.parse(String(init?.body))).toEqual(input);
  });

  it('checks a key with the address and the secret shown, and returns what the vendor said', async () => {
    const fetchMock = answer({ ok: false, detail: 'TEST-refused' });
    const shown = providerKey({ id: 'TEST-k', secretVersion: 3 });
    expect(await checkProviderKey('TEST-p', shown, 'https://TEST-shown.example.test'))
      .toEqual({ ok: false, detail: 'TEST-refused' });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/llm-providers/TEST-p/keys/TEST-k/check');
    expect(fetchMock.mock.calls[0][1]?.method).toBe('POST');
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body))).toEqual({
      baseUrl: 'https://TEST-shown.example.test', secretVersion: 3,
    });
  });

  it('says the server\'s own words when a key is refused', async () => {
    answer('a harness credential named "TEST-key" already exists', 409);
    await expect(addProviderKey('TEST-p', input)).rejects.toThrow('a harness credential named "TEST-key" already exists');
  });
});

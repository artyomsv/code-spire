import { errorMessage } from '../../apiError';
import { apiFetch } from '../../auth';
import { refusalText } from './registryWords';

// Image registries (Settings -> Image registries): the logins of the registries where the app may save images, and the
// one that is selected for it. A secret is only ever sent, never received.

export interface ImageRegistry {
  id: string;
  /** The host, with its port when it has one. */
  address: string;
  /** Empty when images are at the top of the registry. */
  path: string;
  username: string;
  /** False when the saved secret, or the saved address, cannot be used: the values are typed again. */
  secretSet: boolean;
  /** Whether this is the one place where the app saves its images. */
  selected: boolean;
  /** Goes back with an edit. The server refuses an edit of a registry that somebody else changed since. */
  revision: number;
}

/** What the form sends. An empty secret means the saved one. */
export interface RegistryValues {
  address: string;
  path: string;
  username: string;
  secret: string;
}

/** `cause` is one of the server's names for a failure, null when the test passed. */
export interface RegistryTestResult {
  ok: boolean;
  cause: string | null;
}

/** The server changed nothing, and said why by name. The message is the sentence for that name. */
export class RegistryRefusedError extends Error {
  readonly reason: string;

  constructor(reason: string) {
    super(refusalText(reason));
    this.reason = reason;
  }
}

export const imageRegistriesKey = ['image-registries'] as const;

const PATH = '/api/settings/image-registries';
const pathOf = (id: string) => `${PATH}/${encodeURIComponent(id)}`;

function send(path: string, method: string, body: unknown): Promise<Response> {
  return apiFetch(path, { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
}

function reasonIn(body: string): string | null {
  try {
    const answer: unknown = JSON.parse(body);
    if (typeof answer !== 'object' || answer === null || !('reason' in answer)) return null;
    return typeof answer.reason === 'string' ? answer.reason : null;
  } catch {
    return null;
  }
}

async function fail(res: Response, fallback: string): Promise<never> {
  const reason = reasonIn(await res.clone().text());
  if (reason !== null) throw new RegistryRefusedError(reason);
  throw new Error(await errorMessage(res, fallback));
}

/** Every call but a test answers with the whole list, because one change can move the selection. */
async function listIn(res: Response, fallback: string): Promise<ImageRegistry[]> {
  if (!res.ok) return fail(res, fallback);
  const rows: unknown = await res.json();
  if (!Array.isArray(rows)) throw new Error(`${fallback}: the answer is not a list`);
  return rows as ImageRegistry[];
}

export async function listImageRegistries(): Promise<ImageRegistry[]> {
  return listIn(await apiFetch(PATH), 'Failed to load the image registries');
}

export async function addImageRegistry(values: RegistryValues): Promise<ImageRegistry[]> {
  return listIn(await send(PATH, 'POST', values), 'Failed to save the registry');
}

export async function changeImageRegistry(id: string, revision: number, values: RegistryValues): Promise<ImageRegistry[]> {
  return listIn(await send(pathOf(id), 'PUT', { ...values, revision }), 'Failed to save the registry');
}

export async function selectImageRegistry(id: string): Promise<ImageRegistry[]> {
  return listIn(await apiFetch(`${pathOf(id)}/selected`, { method: 'PUT' }), 'Failed to select the registry');
}

export async function deleteImageRegistry(id: string): Promise<ImageRegistry[]> {
  return listIn(await apiFetch(pathOf(id), { method: 'DELETE' }), 'Failed to delete the registry');
}

/** Tries a login and saves nothing in the app. `id` names the registry whose saved secret an empty one means. */
export async function testImageRegistry(id: string | null, values: RegistryValues): Promise<RegistryTestResult> {
  const res = await send(`${PATH}/test`, 'POST', id === null ? values : { ...values, id });
  if (!res.ok) return fail(res, 'Failed to test the registry');
  return res.json();
}

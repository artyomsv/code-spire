import type { ImageRegistry, RegistryTestResult, RegistryValues } from './imageRegistriesApi';
import { isBlank, strip } from './javaText';

// The words of the page Image registries. The server sends names, never sentences, and a name that is not listed here gets
// an honest general sentence.

export type RegistryField = keyof RegistryValues;

/** The fields that the page may hold. The secret stays in its input. */
export type RegistryPlace = Omit<RegistryValues, 'secret'>;

interface Refusal {
  text: string;
  /** The field that the person has to change. */
  field?: RegistryField;
}

const REFUSALS: ReadonlyMap<string, Refusal> = new Map<string, Refusal>([
  ['registry_address_invalid', {
    text: 'The address is not valid. Type a host name, with its port when it has one, such as registry.example.com:5000.',
    field: 'address',
  }],
  ['registry_not_https', {
    text: 'A registry is called over HTTPS only. Type the address without http:// or another scheme in front.',
    field: 'address',
  }],
  ['registry_address_has_path', {
    text: 'The address has a path in it. Type only the host in Address, and the rest in Path.',
    field: 'address',
  }],
  ['registry_path_invalid', {
    text: 'The path is not valid. Use lower-case names with a slash between them, such as team/checks.',
    field: 'path',
  }],
  ['registry_path_required', {
    text: 'Docker Hub needs a path. Type the name of your account or organization in Path.',
    field: 'path',
  }],
  ['registry_username_invalid', {
    text: 'The user name is missing or not valid. It can have 255 characters at most, and no colon.',
    field: 'username',
  }],
  ['registry_secret_required', {
    text: 'Type the secret. A saved secret is used only with the address, path and user name that it was saved with.',
    field: 'secret',
  }],
  ['registry_revision_required', {
    text: 'The page did not say which version of the registry it showed, so nothing was saved. Reload the page and try again.',
  }],
  ['registry_unknown', { text: 'This registry is not there any more. Somebody else deleted it.' }],
  ['registry_changed', { text: 'Somebody else changed this registry, so yours was not saved.' }],
  ['registry_exists', {
    text: 'A registry with this address and path is saved already. Edit that one, or type another path.',
    field: 'address',
  }],
]);

const CAUSES: ReadonlyMap<string, string> = new Map([
  ['unreachable', 'The app could not reach the registry. Check the address, and that the registry has a certificate that the app trusts.'],
  ['refused_login', 'The registry did not accept the user name and the secret.'],
  ['refused_write', 'The registry does not let this login save images at this path, or it did not keep what was saved.'],
  ['forbidden_address', 'The app must not call this address, or the registry sent it to one that it must not call. Nothing was sent there.'],
  ['timed_out', 'The test took too long, so the app stopped it. The registry can be slow or out of reach.'],
  ['stopped', 'The test was stopped before it ended. Try again.'],
]);

const DUPLICATE_ON_EDIT = 'Another row has the same address and path. '
  + 'If you want to keep this row, you can delete the other row and try again.';

export function refusalText(reason: string): string {
  return REFUSALS.get(reason)?.text ?? `The server refused this for a reason that this page does not know: ${reason || 'none given'}.`;
}

export function refusedField(reason: string): RegistryField | null {
  return REFUSALS.get(reason)?.field ?? null;
}

/** Only a plain yes with no cause is a pass. */
export function hasPassed(result: RegistryTestResult): boolean {
  return result.ok === true && !result.cause;
}

/** It says only what the test proves. Whether a stranger can read the images is not tested. */
export function testText(result: RegistryTestResult): string {
  if (hasPassed(result)) return 'Test passed: the app can save and read images here.';
  const known = result.cause ? CAUSES.get(result.cause) : undefined;
  return known ?? `The test did not pass, for a reason that this page does not know: ${result.cause || 'none given'}.`;
}

export function nameOf(registry: Pick<ImageRegistry, 'address' | 'path'>): string {
  return registry.path ? `${registry.address}/${registry.path}` : registry.address;
}

/** How a delete starts when somebody else changed the registry after the dialog opened. */
export const NOT_DELETED = 'Somebody else changed this registry, so it was not deleted.';

/** What the registry is now, so that a second Delete is a decision about that. */
export function changedBeforeDelete(current: ImageRegistry): string {
  return `${NOT_DELETED} It is now ${nameOf(current)}, and the app signs in as ${current.username}. `
    + `Press Delete again to delete it as it is now.`;
}

/** With or without the port it is the same registry, and the server saves it without. */
const DOCKER_HUB_WITH_PORT = /^((?:index\.|registry-1\.)?docker\.io):443$/;

/** The form in which the server compares two logins: it takes off what a browser puts around an address. */
function locationOf({ address, path }: RegistryPlace): string {
  const host = strip(address).toLowerCase().replace(/^https:\/\//, '').replace(/\/$/, '')
    .replace(DOCKER_HUB_WITH_PORT, '$1');
  return JSON.stringify([host, strip(path).replace(/\/$/, '').replace(/^\//, '')]);
}

export function duplicateEditText(typed: RegistryPlace, saved: ImageRegistry): string {
  return locationOf(typed) === locationOf(saved)
    ? DUPLICATE_ON_EDIT
    : 'Another login already uses this address and path. Correct the address or path and try again.';
}

/** Whether the saved secret may not be used for what is typed, or cannot be used at all. */
export function needsSecret(typed: RegistryPlace, saved: ImageRegistry | null): boolean {
  return saved === null || saved.secretSet !== true || locationOf(typed) !== locationOf(saved)
    || strip(typed.username) !== strip(saved.username);
}

/** What the page can refuse without the server, by the name that the server would give. */
export function missingIn(typed: RegistryPlace, saved: ImageRegistry | null, isSecretTyped: boolean): string | null {
  if (isBlank(typed.address)) return 'registry_address_invalid';
  if (isBlank(typed.username)) return 'registry_username_invalid';
  return needsSecret(typed, saved) && !isSecretTyped ? 'registry_secret_required' : null;
}

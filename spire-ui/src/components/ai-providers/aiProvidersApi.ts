import type { QueryClient } from '@tanstack/react-query';
import {
  harnessCredentialsKey, llmCatalogKey, llmDefaultModelKey, llmProvidersKey, throwResponse,
} from '../../api';
import { apiFetch } from '../../auth';
import { invalidateLive } from '../../liveCache';
import { usageKey } from '../../usageApi';
import { preparationKeys } from '../work-items/workQueries';

// The API keys of one LLM provider (/api/llm-providers/{id}/keys). Switching a key off or on, deleting it and clearing
// its rejection are in api.ts with the harness credentials, because seats use them too.

/** What a key spent since its last reset, beside its budget. A reset is at midnight UTC. */
export interface KeyBudget {
  /** Null when the key has no budget. */
  limitMillicents: number | null;
  resetDay: number;
  spentMillicents: number;
  /** Calls of this period with no price, which the budget cannot see. */
  unpricedCalls: number;
  periodStart: string;
  resetsAt: string;
  reached: boolean;
}

/** A key as the API returns it. There is no field for the secret: a read can never carry one. */
export interface KeyView {
  id: string;
  providerId: string;
  label: string;
  enabled: boolean;
  rejectedAt: string | null;
  rateLimitedUntil: string | null;
  lastUsedAt: string | null;
  /** When the secret was last replaced; null when it never was. */
  keyChangedAt: string | null;
  /** Which secret the key holds: a counter, never the secret. A replaced key keeps its id and gets the next number. */
  secretVersion: number;
  /** The provider has another address than the one this key was accepted at, so it pays for nothing until a check there passes. */
  waitsForCheck: boolean;
  budget: KeyBudget;
}

export interface KeyInput {
  label: string;
  /** Write-only. Null on an edit keeps the stored secret; a new key needs one. */
  apiKey: string | null;
  /** The provider's address as the operator saw it. The server needs it with an `apiKey`, and refuses another one. */
  baseUrl: string | null;
  /** Null means no budget. */
  budgetMillicents: number | null;
  /** 1 to 31, UTC. */
  budgetResetDay: number;
}

/** What a check names: the key, and the secret it had when the row was shown. */
export type CheckedKey = Pick<KeyView, 'id' | 'secretVersion'>;

interface CheckInput {
  baseUrl: string;
  secretVersion: number;
}

export interface KeyCheck {
  ok: boolean;
  /** Why the check failed; null when it passed. */
  detail: string | null;
}

export const providerKeysKey = (providerId: string) => ['provider-keys', providerId] as const;

const keysPath = (providerId: string) => `/api/llm-providers/${encodeURIComponent(providerId)}/keys`;
const keyPath = (providerId: string, keyId: string) => `${keysPath(providerId)}/${encodeURIComponent(keyId)}`;

const jsonBody = (method: 'POST' | 'PUT', input: KeyInput | CheckInput): RequestInit => ({
  method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input),
});

export async function fetchProviderKeys(providerId: string): Promise<KeyView[]> {
  const res = await apiFetch(keysPath(providerId));
  if (!res.ok) return throwResponse(res, 'Failed to load the keys');
  return res.json();
}

/** The server tests the key with the vendor first, so a refused one is not stored. */
export async function addProviderKey(providerId: string, input: KeyInput): Promise<KeyView> {
  const res = await apiFetch(keysPath(providerId), jsonBody('POST', input));
  if (!res.ok) return throwResponse(res, 'Failed to add the key');
  return res.json();
}

export async function updateProviderKey(providerId: string, keyId: string, input: KeyInput): Promise<KeyView> {
  const res = await apiFetch(keyPath(providerId, keyId), jsonBody('PUT', input));
  if (!res.ok) return throwResponse(res, 'Failed to save the key');
  return res.json();
}

/**
 * Asks the vendor at `baseUrl`, the address the operator saw, about the stored key. The server refuses another address
 * than the provider's own, and a key whose secret was replaced since the row was read. It records a pass or a refusal, so read the keys again after it.
 */
export async function checkProviderKey(providerId: string, key: CheckedKey, baseUrl: string): Promise<KeyCheck> {
  const res = await apiFetch(`${keyPath(providerId, key.id)}/check`,
    jsonBody('POST', { baseUrl, secretVersion: key.secretVersion }));
  if (!res.ok) return throwResponse(res, 'Failed to check the key');
  return res.json();
}

/** Re-reads what a change of one key can move: its provider's keys, the pool, the provider's usable keys, the usage. */
export async function invalidateProviderKeys(client: QueryClient, providerId: string): Promise<void> {
  await Promise.all([
    invalidateLive(client, providerKeysKey(providerId)),
    invalidateLive(client, harnessCredentialsKey),
    invalidateLive(client, llmProvidersKey),
    invalidateLive(client, usageKey),
  ]);
}

/** Re-reads what a change of a provider or a model can move. */
export async function invalidateLlmSettings(client: QueryClient): Promise<void> {
  await Promise.all([
    invalidateLive(client, llmProvidersKey),
    invalidateLive(client, preparationKeys.llmModels()),
    invalidateLive(client, llmCatalogKey),
    invalidateLive(client, llmDefaultModelKey),
    invalidateLive(client, harnessCredentialsKey),
  ]);
}

/** A failure as text. Two refusals arrive as a bare reason and get a sentence; the rest is the server's own text. */
export function failureText(failure: unknown): string {
  const message = failure instanceof Error ? failure.message : String(failure);
  if (message.includes('provider_has_active_keys')) return 'Switch off the keys of this provider before you delete it.';
  if (message.includes('harness_credential_still_on')) return 'Switch the key off before you delete it.';
  return message;
}

/** A budget whose reset has passed: its numbers belong to the period before, so they are not today's. */
export function isPastReset(budget: KeyBudget): boolean {
  return new Date(budget.resetsAt) <= new Date();
}

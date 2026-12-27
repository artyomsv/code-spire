import type { LlmProviderInput, LlmProviderView, LlmType } from '../../api';

// What the provider panel types and what the server gets of it. The first key is in neither: it stays in its input.

const DEFAULT_BASE_URLS: Record<string, string> = {
  openai: 'https://api.openai.com/v1',
  anthropic: 'https://api.anthropic.com/v1',
  gemini: 'https://generativelanguage.googleapis.com/v1beta',
};

/** The default API base URL for a provider type ('' when unknown). */
export function defaultBaseUrl(type: string): string {
  return DEFAULT_BASE_URLS[type] ?? '';
}

/** The operator wrote no address of their own, so it may follow the type. */
export function isUntouchedAddress(baseUrl: string): boolean {
  return !baseUrl.trim() || Object.values(DEFAULT_BASE_URLS).includes(baseUrl);
}

const withoutTrailingSlash = (baseUrl: string) => baseUrl.trim().replace(/\/+$/, '');

/** An edit gives the provider another address. The server compares in the same way: a trailing slash is no other one. */
export function movesAddress(fields: ProviderFields, initial: LlmProviderView | null): boolean {
  return initial !== null && withoutTrailingSlash(fields.baseUrl) !== withoutTrailingSlash(initial.baseUrl);
}

export interface ProviderFields {
  name: string;
  type: LlmType;
  baseUrl: string;
  temperature: string;
  maxTokens: string;
  isDefault: boolean;
  defaultModel: string;
}

export function fieldsOf(provider: LlmProviderView | null): ProviderFields {
  return {
    name: provider?.name ?? '',
    type: provider?.type ?? 'openai',
    baseUrl: provider?.baseUrl ?? defaultBaseUrl('openai'),
    temperature: String(provider?.temperature ?? 0.2),
    maxTokens: provider?.maxTokens != null ? String(provider.maxTokens) : '',
    isDefault: provider?.isDefault ?? false,
    defaultModel: '',
  };
}

/** What the server gets. An edit carries no key and no default: both have actions of their own. */
export function inputOf(fields: ProviderFields, initial: LlmProviderView | null, apiKey: string): LlmProviderInput {
  const input: LlmProviderInput = {
    name: fields.name.trim(),
    type: fields.type,
    baseUrl: fields.baseUrl.trim(),
    temperature: fields.temperature.trim() === '' ? undefined : Number(fields.temperature),
    maxTokens: fields.maxTokens.trim() === '' ? null : Number(fields.maxTokens),
    enabled: initial?.enabled ?? true,
  };
  if (initial) return input;
  return {
    ...input,
    apiKey: apiKey.trim() || undefined,
    isDefault: fields.isDefault,
    defaultModel: fields.isDefault && fields.defaultModel ? fields.defaultModel : undefined,
  };
}

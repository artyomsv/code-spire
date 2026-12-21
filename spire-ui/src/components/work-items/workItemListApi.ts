import { throwResponse, type WorkItemPage } from '../../api';
import { apiFetch } from '../../auth';
import type { ReviewRepository } from '../../reviewListTypes';

export async function getWorkItemRepositories(): Promise<ReviewRepository[]> {
  const response = await apiFetch('/api/work-items/repositories');
  if (!response.ok) return throwResponse(response, 'Failed to load work item repositories');
  return response.json();
}

export interface WorkItemListOptions {
  readonly offset?: number;
  readonly limit?: number;
  readonly statuses?: readonly string[];
  readonly repo?: string;
}

export async function getWorkItems(options: WorkItemListOptions = {}): Promise<WorkItemPage> {
  const { offset = 0, limit = 50, statuses = [], repo } = options;
  const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
  if (statuses.length) params.set('status', statuses.join(','));
  if (repo) params.set('repo', repo);
  const response = await apiFetch(`/api/work-items?${params}`);
  if (!response.ok) return throwResponse(response, 'Failed to load work items');
  return response.json();
}

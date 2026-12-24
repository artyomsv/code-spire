import { throwResponse, type WorkItemDetail, type WorkItemSummary } from '../../api';
import { apiFetch } from '../../auth';
import type { ReviewRepository } from '../../reviewListTypes';

export async function getWorkItemRepositories(): Promise<ReviewRepository[]> {
  const response = await apiFetch('/api/work-items/repositories');
  if (!response.ok) return throwResponse(response, 'Failed to load work item repositories');
  return response.json();
}

export interface WorkItemPage {
  /** The list endpoint returns each row's detail view, so a row can draw its journey and next action. */
  items: (WorkItemSummary & Partial<Pick<WorkItemDetail, 'effectiveModes' | 'progress' | 'gate' | 'preparationHealth' | 'queue' | 'preparing'>>)[];
  total: number;
  offset: number;
  limit: number;
  /** Items per status across every page: the workflow status, or `preparing` for an item the factory takes on by itself. Absent from an older server. */
  counts?: Record<string, number>;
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

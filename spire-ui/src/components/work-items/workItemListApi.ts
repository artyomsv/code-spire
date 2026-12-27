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
<<<<<<< HEAD
  /** Counts across pages in the selected repository. Older servers may omit all, which excludes not_eligible. */
=======
  /** Items per status across every page: the workflow status, or `preparing` for an item the factory takes on by itself. Absent from an older server. */
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
  counts?: Record<string, number>;
}

export interface WorkItemListOptions {
  readonly offset?: number;
  readonly limit?: number;
  readonly statuses?: readonly string[];
  readonly repo?: string;
  /** Plain text to find in the ticket number, the title and the label names. It is sent in the body, never in the address. */
  readonly q?: string;
}

/** The words can quote a ticket, and web servers log the address of a request, so a search is a POST that changes nothing. */
function search(q: string, page: Record<string, string>): Promise<Response> {
  return apiFetch('/api/work-items/search', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ...page, q }),
  });
}

export async function getWorkItems(options: WorkItemListOptions = {}): Promise<WorkItemPage> {
  const { offset = 0, limit = 50, statuses = [], repo, q } = options;
  const page: Record<string, string> = { offset: String(offset), limit: String(limit) };
  if (statuses.length) page.status = statuses.join(',');
  if (repo) page.repo = repo;
  const response = await (q ? search(q, page) : apiFetch(`/api/work-items?${new URLSearchParams(page)}`));
  if (!response.ok) return throwResponse(response, 'Failed to load work items');
  return response.json();
}

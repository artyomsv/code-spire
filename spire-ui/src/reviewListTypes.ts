/** How many of a head's checks finished (`done`, the failed ones included) and failed, out of `total`. */
export interface CheckCounts {
  done: number;
  failed: number;
  total: number;
  /** The set counted (V151); null or absent when not known, so no set is named. */
  scope?: 'REQUIRED' | 'ALL' | null;
}

/** What a review's list row and detail say of its wait for checks. Both are absent from an older server. */
export interface ReviewChecksState {
  /** Only while the review waits for its checks or was skipped on them; null when unknown. */
  checks?: CheckCounts | null;
  /** The review waits for checks that cannot start: the pull request conflicts with its base. */
  waitsOnConflict?: boolean;
}

/** A repository a list can be narrowed to. `key` is opaque: the server made it and reads it back. */
export interface ReviewRepository {
  key: string;
  providerType: string;
  workspace: string;
  slug: string;
  /** The forge's host, which tells two instances of one forge type apart. The reviews list does not send it. */
  forgeHost?: string;
}

/** The reviews list's chips. The server decides which chip a status falls under (`ReviewChip`). */
export type ChipFilter = 'all' | 'reviewing' | 'completed' | 'failed' | 'closed';

/** What a page of the reviews list is asked with. */
export interface ReviewPageParams {
  offset: number;
  limit: number;
  filter: ChipFilter;
  /** The search, trimmed; empty means none. */
  q: string;
  includeArchived: boolean;
  /** Leaves out live reviews of merged and closed pull requests; an included archived review keeps any state. */
  openOnly: boolean;
  /** The key of the one repository to show; empty means all. */
  repo: string;
}

/** How many of a head's checks finished (`done`, the failed ones included) and failed, out of `total`. */
export interface CheckCounts {
  done: number;
  failed: number;
  total: number;
  /** The set counted (V151); null or absent when not known, so no set is named. */
  scope?: 'REQUIRED' | 'ALL' | null;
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

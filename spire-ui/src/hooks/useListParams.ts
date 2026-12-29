import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router';

/** Rows a page of a server-paged list holds. */
export const PAGE_SIZE = 50;

export interface ListParams<F extends string> {
  filter: F;
  /** The search, trimmed; empty means none. */
  q: string;
  /** The first row of the page, counted from 0. */
  offset: number;
  archived: boolean;
  /** Merged and closed pull requests are shown too (`?closed=1`). */
  closed: boolean;
  /** The one repository shown (`?repo=`), or empty for all. */
  repo: string;
  setFilter: (filter: F) => void;
  /** Opens a filter without the search, so it shows every row that its count promises. */
  setFilterOnly: (filter: F) => void;
  setQuery: (q: string) => void;
  setOffset: (offset: number) => void;
  setArchived: (on: boolean) => void;
  setClosed: (on: boolean) => void;
  setRepo: (repo: string) => void;
  /** Moves a page that is past the end of `total` rows back onto the list. */
  clampTo: (total: number) => void;
}

interface ListParamsOptions<F extends string> {
  filters: readonly F[];
  fallback: F;
  /** Other URL keys a new filter, repository or archive choice clears, such as an open panel's. */
  resetKeys?: readonly string[];
}

/**
 * A list's filter, search and page, kept in the URL so Back and a shared link land on the same rows. The page is
 * 1-based in the URL and an offset here; a default value is left out of the URL. A new filter, search, repository or archive choice
 * starts at page 1. A search clears no `resetKeys`: it is sent 300 ms after the typing, and would close a panel opened since.
 * A page change is a history entry; a search keystroke and a clamp replace the current one.
 */
export function useListParams<F extends string>({ filters, fallback, resetKeys = [] }: ListParamsOptions<F>): ListParams<F> {
  const [params, setParams] = useSearchParams();
  const asked = params.get('filter');
  const filter = filters.find((f) => f === asked) ?? fallback;
  const pageNumber = Number(params.get('page'));
  const offset = Number.isInteger(pageNumber) && pageNumber > 1 ? (pageNumber - 1) * PAGE_SIZE : 0;

  function change(edit: (next: URLSearchParams) => void, replace: boolean, restart: boolean) {
    const next = new URLSearchParams(params);
    edit(next);
    if (restart) {
      next.delete('page');
      resetKeys.forEach((key) => next.delete(key));
    }
    setParams(next, { replace });
  }
  const put = (next: URLSearchParams, key: string, value: string | null) => (value ? next.set(key, value) : next.delete(key));

  return {
    filter,
    q: (params.get('q') ?? '').trim(),
    offset,
    archived: params.get('archived') === '1',
    closed: params.get('closed') === '1',
    repo: params.get('repo') ?? '',
    setFilter: (f) => change((next) => put(next, 'filter', f === fallback ? null : f), false, true),
    setFilterOnly: (f) => change((next) => { put(next, 'filter', f === fallback ? null : f); next.delete('q'); }, false, true),
    setQuery: (q) => change((next) => { put(next, 'q', q.trim() || null); next.delete('page'); }, true, false),
    setOffset: (o) => change((next) => put(next, 'page', o > 0 ? String(Math.floor(o / PAGE_SIZE) + 1) : null), false, false),
    setArchived: (on) => change((next) => put(next, 'archived', on ? '1' : null), false, true),
    setClosed: (on) => change((next) => put(next, 'closed', on ? '1' : null), false, true),
    setRepo: (repo) => change((next) => put(next, 'repo', repo || null), false, true),
    clampTo: (total) => {
      if (offset === 0 || offset < total) return;
      const last = total === 0 ? 0 : Math.floor((total - 1) / PAGE_SIZE) * PAGE_SIZE;
      change((next) => put(next, 'page', last > 0 ? String(last / PAGE_SIZE + 1) : null), true, false);
    },
  };
}

/** How long the typing pauses before a search is sent. */
const SEARCH_PAUSE_MS = 300;

/**
 * The search box's text, sent once typing pauses; a URL change (Back, a shared link) puts its search in the box, and what was
 * typed but not sent yet is dropped.
 */
export function useSearchText(q: string, setQuery: (q: string) => void) {
  const [text, setText] = useState(q);
  /** The search the box last sent or took from the URL. A URL with another one was changed by something else. */
  const known = useRef(q);
  // setQuery writes the URL of its own render, so the newest one is used, or a filter chosen while typing would be undone.
  const send = useRef(setQuery);
  useEffect(() => { send.current = setQuery; });

  useEffect(() => {
    if (text.trim() === q) return;
    const timer = setTimeout(() => {
      known.current = text.trim();
      send.current(text);
    }, SEARCH_PAUSE_MS);
    return () => clearTimeout(timer);
  }, [text, q]);

  useEffect(() => {
    if (q !== known.current) setText(q);
    known.current = q;
  }, [q]);
  return [text, setText] as const;
}

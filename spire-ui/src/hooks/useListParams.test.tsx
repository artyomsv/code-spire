import { act, cleanup, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { useListParams, useSearchText } from './useListParams';

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

const FILTERS = ['all', 'failed', 'closed'] as const;

/** The hook, with the URL it wrote and a way to press Back. */
function listAt(url: string, resetKeys: readonly string[] = []) {
  const wrapper = ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={[url]}>{children}</MemoryRouter>;
  return renderHook(() => ({
    list: useListParams({ filters: FILTERS, fallback: 'all', resetKeys }),
    location: useLocation(),
    navigate: useNavigate(),
  }), { wrapper });
}

it('reads a 1-based page from the URL as an offset', () => {
  expect(listAt('/?page=3').result.current.list.offset).toBe(100);
});

it('reads a page that is not a whole number above 1 as the first page', () => {
  expect(listAt('/?page=abc').result.current.list.offset).toBe(0);
  expect(listAt('/?page=0').result.current.list.offset).toBe(0);
});

it('reads an unknown filter as the fallback', () => {
  expect(listAt('/?filter=TEST-nope').result.current.list.filter).toBe('all');
});

it('starts a new filter at page 1 and clears the keys it is told to', () => {
  const { result } = listAt('/?page=3&decide=TEST-item&keep=1', ['decide']);

  act(() => result.current.list.setFilter('failed'));

  expect(result.current.location.search).toBe('?keep=1&filter=failed');
});

it('starts a new search at page 1 and keeps the search trimmed', () => {
  const { result } = listAt('/?page=3');

  act(() => result.current.list.setQuery('  TEST-repo '));

  expect(result.current.location.search).toBe('?q=TEST-repo');
  expect(result.current.list.q).toBe('TEST-repo');
});

it('keeps an open panel when a search arrives', () => {
  const { result } = listAt('/?page=3&decide=TEST-item', ['decide']);

  act(() => result.current.list.setQuery('TEST-repo'));

  expect(result.current.location.search).toBe('?decide=TEST-item&q=TEST-repo');
});

it('opens a filter without the search', () => {
  const { result } = listAt('/?q=TEST-words&page=3&decide=TEST-item&repo=TEST-a', ['decide']);

  act(() => result.current.list.setFilterOnly('failed'));

  expect(result.current.location.search).toBe('?repo=TEST-a&filter=failed');
});

it('starts another repository at page 1 and leaves "all" out of the URL', () => {
  const { result } = listAt('/?page=3&filter=failed');

  act(() => result.current.list.setRepo('github:TEST-WS/TEST-repo'));
  expect(result.current.list.repo).toBe('github:TEST-WS/TEST-repo');
  expect(result.current.list.offset).toBe(0);
  expect(result.current.list.filter).toBe('failed');

  act(() => result.current.list.setRepo(''));
  expect(result.current.location.search).toBe('?filter=failed');
});

it('leaves the default filter and the first page out of the URL', () => {
  const { result } = listAt('/?filter=failed&page=2');

  act(() => result.current.list.setFilter('all'));

  expect(result.current.location.search).toBe('');
});

it('lets Back return to the page before', () => {
  const { result } = listAt('/');

  act(() => result.current.list.setOffset(50));
  expect(result.current.list.offset).toBe(50);
  act(() => { void result.current.navigate(-1); });

  expect(result.current.list.offset).toBe(0);
});

it('moves a page past the end back to the last page', () => {
  const { result } = listAt('/?page=3');

  act(() => result.current.list.clampTo(60));

  expect(result.current.list.offset).toBe(50);
});

it('moves an emptied page back to the first page', () => {
  const { result } = listAt('/?page=2');

  act(() => result.current.list.clampTo(0));

  expect(result.current.list.offset).toBe(0);
  expect(result.current.location.search).toBe('');
});

it('leaves a page that is still on the list alone', () => {
  const { result } = listAt('/?page=2');

  act(() => result.current.list.clampTo(51));

  expect(result.current.list.offset).toBe(50);
});

/** The search box over a URL that holds `q`; `url` puts another search in it, as Back or a button does. */
function searchBox(q: string) {
  vi.useFakeTimers();
  const setQuery = vi.fn<(q: string) => void>();
  const { result, rerender } = renderHook((props: { q: string }) => useSearchText(props.q, setQuery), { initialProps: { q } });
  return {
    setQuery,
    text: () => result.current[0],
    type: (text: string) => act(() => result.current[1](text)),
    url: (next: string) => rerender({ q: next }),
    pass: (ms: number) => act(() => { vi.advanceTimersByTime(ms); }),
  };
}

it('lets a text through only once it stops changing', () => {
  const box = searchBox('a');

  box.type('ab');
  box.pass(200);
  box.type('abc');
  box.pass(299);
  expect(box.setQuery).not.toHaveBeenCalled();
  box.pass(1);

  expect(box.setQuery.mock.calls).toEqual([['abc']]);
});

it('sends words again that something else took out of the URL a moment ago', () => {
  const box = searchBox('TEST-words');

  box.type('');
  box.url('');
  box.pass(100);
  box.type('TEST-words');
  box.pass(300);

  expect(box.setQuery.mock.calls).toEqual([['TEST-words']]);
});

it('drops words that were not sent yet when something else changes the search', () => {
  const box = searchBox('TEST-first');

  box.type('TEST-draft');
  box.pass(100);
  box.url('TEST-from Back');
  expect(box.text()).toBe('TEST-from Back');
  box.pass(1000);

  expect(box.setQuery).not.toHaveBeenCalled();
});

it('keeps what is typed while the URL takes the words that were sent', () => {
  const box = searchBox('');

  box.type('TEST-a');
  box.pass(300);
  box.type('TEST-ab');
  box.url('TEST-a');

  expect(box.text()).toBe('TEST-ab');
  box.pass(300);
  expect(box.setQuery.mock.calls).toEqual([['TEST-a'], ['TEST-ab']]);
});

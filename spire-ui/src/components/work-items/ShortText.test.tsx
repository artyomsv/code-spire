import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import ShortText from './ShortText';

afterEach(cleanup);
const TICKET = 'https://forge.example.test/TEST-owner/TEST-repo/issues/1';

it('draws code as code and a reference to the own repository as a short link', () => {
  const { container } = render(<ShortText text="TEST `a < b` in TEST-owner/TEST-repo#7." trackerUrl={TICKET} />);
  expect(container.querySelector('code')).toHaveTextContent('a < b');
  expect(screen.getByRole('link', { name: '#7' })).toHaveAttribute('href', 'https://forge.example.test/TEST-owner/TEST-repo/issues/7');
});

it.each([['another repository', TICKET, 'TEST-other/TEST-repo#7'], ['a tracker with other addresses', 'https://tracker.example.test/browse/TEST-1', 'TEST-owner/TEST-repo#7'],
  ['no tracker', undefined, 'TEST-owner/TEST-repo#7'], ['an address that is not a web address', 'javascript:alert(1)//TEST-owner/TEST-repo/issues/1', 'TEST-owner/TEST-repo#7']])('makes no link for %s', (_, trackerUrl, text) => {
  const { container } = render(<ShortText text={text} trackerUrl={trackerUrl} />);
  expect(container.querySelector('a')).toBeNull();
  expect(container).toHaveTextContent(text);
});

it('shows markup as text', () => {
  const { container } = render(<ShortText text="<img src=x> `<b>TEST</b>`" />);
  expect(container.querySelector('img, b')).toBeNull();
  expect(container).toHaveTextContent('<img src=x> <b>TEST</b>');
});

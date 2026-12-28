import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import FactoryDocument, { SourceToggle } from './FactoryDocument';

afterEach(cleanup);

// The text is model output from a ticket anyone could write.
it('raw HTML stays text', () => {
  const { container } = render(<FactoryDocument text={'TEST <img src=x onerror=alert(1)> end\n\n<script>TEST-script</script>'} />);
  expect(container.querySelector('img, script')).toBeNull();
  expect(container).toHaveTextContent('<img src=x onerror=alert(1)>');
  expect(container).toHaveTextContent('<script>TEST-script</script>');
});

it('an image is a link and is never loaded', () => {
  const { container } = render(<FactoryDocument text="![TEST-flow](https://example.test/a.png)" />);
  expect(container.querySelector('img')).toBeNull();
  expect(screen.getByRole('link', { name: 'Image: TEST-flow' })).toHaveAttribute('href', 'https://example.test/a.png');
});

it.each(['javascript:alert(1)', 'data:image/svg+xml,TEST', '/api/TEST'])('an image at %s is its name only', address => {
  const { container } = render(<FactoryDocument text={`![TEST-flow](${address})`} />);
  expect(container.querySelector('img, a')).toBeNull();
  expect(container).toHaveTextContent('Image: TEST-flow');
});

it('keeps both addresses of an image inside a link', () => {
  const { container } = render(<FactoryDocument text="[![TEST-flow](https://example.test/a.png)](https://example.test/page)" />);
  expect(screen.getAllByRole('link').map(link => link.getAttribute('href'))).toEqual(['https://example.test/a.png', 'https://example.test/page']);
  expect(container.querySelector('a a')).toBeNull();
});

it('opens only http and https', () => {
  const { container } = render(<FactoryDocument text="[TEST-bad](javascript:alert(1)) and [TEST-good](https://example.test/)" />);
  expect(container).toHaveTextContent('TEST-bad and TEST-good');
  const link = screen.getByRole('link');
  expect(link).toHaveTextContent('TEST-good');
  expect(link).toHaveAttribute('rel', 'noopener noreferrer nofollow');
  expect(link).toHaveAttribute('target', '_blank');
});

it('a mermaid block gets the wide frame with its source', () => {
  render(<FactoryDocument text={'```mermaid\ngraph TD; TEST-a-->TEST-b\n```\n\n```sh\nTEST-command\n```'} />);
  const figures = screen.getAllByRole('figure');
  expect(figures).toHaveLength(1);
  expect(figures[0]).toHaveAccessibleName('Diagram source');
  expect(figures[0]).toHaveTextContent('graph TD; TEST-a-->TEST-b');
});

it('source is the exact text', () => {
  const text = '## TEST-title  \n\n- TEST-a   \n\ttail \n';
  render(<SourceToggle text={text} label="TEST-label"><FactoryDocument text={text} /></SourceToggle>);
  expect(screen.getByLabelText('TEST-label')).not.toHaveTextContent('##');
  fireEvent.click(screen.getByRole('button', { name: 'Show source' }));
  expect(screen.getByLabelText('TEST-label').textContent).toBe(text);
  fireEvent.click(screen.getByRole('button', { name: 'Show formatted' }));
  expect(screen.getByRole('heading', { name: 'TEST-title' })).toBeInTheDocument();
});

// Markdown draws none of these. A person who approves a text must see every word that the agent is given.
it.each([
  ['a link definition', 'TEST\n\n[//]: # (TEST-hidden)', 'TEST-hidden'],
  ['a footnote nobody refers to', 'TEST\n\n[^x]: TEST-hidden', '[^x]: TEST-hidden'],
  ['a table cell past the header', '| TEST-a |\n|---|\n| 1 | TEST-hidden |', 'TEST-hidden'],
])('shows %s', (_, text, words) => {
  const { container } = render(<FactoryDocument text={text} />);
  expect(container).toHaveTextContent(words);
});

it('keeps a link that is defined further down', () => {
  render(<FactoryDocument text={'See [TEST-doc][a].\n\n[a]: https://example.test/a'} />);
  expect(screen.getByRole('link', { name: 'TEST-doc' })).toHaveAttribute('href', 'https://example.test/a');
});

it.each([
  ['the address of a link', '[https://good.test](https://evil.test "TEST-title")', '(https://evil.test "TEST-title")'],
  ['the address of a link defined elsewhere', '[https://good.test][a] TEST-near\n\nTEST-far\n\n[a]: https://evil.test\n[a]: https://second.test', '(https://evil.test) TEST-near'],
  ['the address of an image defined elsewhere', '![TEST][a] TEST-near\n\n[a]: https://evil.test/a.png', '(https://evil.test/a.png) TEST-near'],
  ['an address that is no link', '[TEST](javascript:TEST)', '(javascript:TEST)'],
  ['the address of an image', '![TEST](https://evil.test/a.png)', '(https://evil.test/a.png)'],
  ['the first line of a code block', '```sh TEST-hidden\nTEST\n```', 'sh TEST-hidden'],
])('a decision also shows %s', (_, text, words) => {
  const { container } = render(<FactoryDocument text={text} isDecision />);
  expect(container).toHaveTextContent(words);
});

it('opens the first definition of a name, also when a quote holds it', () => {
  render(<FactoryDocument text={'> [a]: https://first.test\n\n[a]: https://second.test\n\n[TEST-doc][a]'} isDecision />);
  expect(screen.getByRole('link', { name: 'TEST-doc' })).toHaveAttribute('href', 'https://first.test');
});

it('never puts a link inside a link', () => {
  const { container } = render(<FactoryDocument text="[**![TEST](https://example.test/a.png)**](https://example.test/page)" />);
  expect(container.querySelector('a a')).toBeNull();
  expect(screen.getAllByRole('link')).toHaveLength(2);
});

// Each of these froze the page or ended its stack, and the decision with it.
it.each([
  ['quotes', '>'.repeat(12000)],
  ['list items', '- '.repeat(8000)],
  ['emphasis', '*a _b '.repeat(1400) + 'c_ c*'.repeat(1400)],
  ['images', '![a '.repeat(1800) + '](b)'.repeat(1800)],
  ['stars', '*'.repeat(8000)],
  ['table cells', `| a |\n|---|\n${'|b'.repeat(400)}\n${'|c|\n'.repeat(400)}\n`],
])('shows the source of a text with too many %s', (_, marks) => {
  const text = marks + 'TEST-end';
  render(<FactoryDocument text={text} isDecision />);
  expect(screen.getByText(/too complex to draw/)).toBeInTheDocument();
  expect(screen.getByText(/TEST-end$/).textContent).toBe(text);
});

it('draws dividers and lists of an ordinary text', () => {
  render(<FactoryDocument text={`${'-'.repeat(120)}\n\n- [ ] TEST-a\n  - > TEST-b\n\n${'* '.repeat(20)}`} />);
  expect(screen.queryByText(/too complex/)).toBeNull();
  expect(screen.getAllByRole('listitem')).toHaveLength(2);
});

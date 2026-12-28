import { expect, it } from 'vitest';
import { documentSections, listParts } from './documentSections';

const titles = (markdown: string) => documentSections(markdown).sections.map(section => section.title);

it('cuts at the headings and keeps what stands before them', () => {
  expect(documentSections('TEST-intro\n## Context\nTEST-a\n### TEST-sub\nTEST-b\n## Outcome\nTEST-c')).toEqual({
    intro: 'TEST-intro',
    sections: [{ title: 'Context', body: 'TEST-a\n### TEST-sub\nTEST-b' }, { title: 'Outcome', body: 'TEST-c' }],
  });
});

it('keeps a single title above the sections in the introduction', () => {
  const { intro, sections } = documentSections('# TEST-title\n\n## Context\nTEST-a\n## Outcome\nTEST-c');
  expect(intro).toBe('# TEST-title\n');
  expect(sections.map(section => section.title)).toEqual(['Context', 'Outcome']);
});

it('reads no heading inside a fenced block', () => {
  expect(titles('## Context\n```sh\n# TEST-comment\n~~~\n```\n## Outcome\nTEST')).toEqual(['Context', 'Outcome']);
  // A longer fence is not closed by a shorter one, and one that never closes runs to the end.
  expect(titles('## Context\n````\n```\n## TEST-code\n````\n## Outcome')).toEqual(['Context', 'Outcome']);
  expect(titles('## Context\n```\n## TEST-code')).toEqual(['Context']);
});

it.each([
  ['no heading', 'TEST-one\n\nTEST-two'],
  ['only level three', '### TEST-a\nTEST-one\n### TEST-b\nTEST-two'],
  ['a hash in a fence', '## TEST-a\n```\n# TEST-code\n```\nTEST-after'],
  ['two equal headings', '## TEST-a\nTEST-one\n## TEST-a\nTEST-two'],
  ['a level above the first one', '## TEST-a\nTEST-one\n# TEST-b\nTEST-two\n# TEST-c'],
  ['an empty text', ''],
])('keeps every line: %s', (_, markdown) => {
  const { intro, sections } = documentSections(markdown);
  const joined = [intro, ...sections.flatMap(section => [section.title, section.body])].join('\n');
  for (const line of markdown.split('\n')) expect(joined).toContain(line.replace(/^#+ /, ''));
});

it('keeps an item that is indented with a tab inside its parent', () => {
  expect(listParts('- TEST-parent\n\t- TEST-child\n\n\tTEST-more\n- TEST-next')?.items).toEqual(['TEST-parent\n- TEST-child\n\nTEST-more', 'TEST-next']);
});

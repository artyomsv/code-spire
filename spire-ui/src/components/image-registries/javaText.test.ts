import { expect, it } from 'vitest';
import { isBlank, strip } from './javaText';

const named = (codes: number[]) => codes.map(code => [code.toString(16), String.fromCharCode(code)] as const);

/** Character.isWhitespace of Java: these are, and the second list is not although it looks like it. */
const WHITE = [
  0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
  0x2008, 0x2009, 0x200a, 0x2028, 0x2029, 0x205f, 0x3000,
];
const NOT_WHITE = [0x00a0, 0x2007, 0x202f, 0xfeff, 0x0085, 0x200b];

it.each(named(WHITE))('takes off U+%s at both ends, and keeps it inside', (_code, space) => {
  expect(strip(`${space}TEST${space}robot${space}`)).toBe(`TEST${space}robot`);
  expect(isBlank(space)).toBe(true);
});

it.each(named(NOT_WHITE))('keeps U+%s, as the server does', (_code, mark) => {
  expect(strip(`${mark}TEST${mark}`)).toBe(`${mark}TEST${mark}`);
  expect(isBlank(mark)).toBe(false);
});

it('takes an empty text for blank', () => {
  expect(strip('')).toBe('');
  expect(isBlank('')).toBe(true);
});

import { expect, it } from 'vitest';
import { keptIn } from './runKeptIn';

it.each([
  ['STORE', null, 'S3 build store'],
  ['DISK', null, 'Disk'],
  ['DISK', 'not_supported', 'Disk, although S3 was selected: this run worker does not put builds in a build store yet'],
  ['DISK', 'a_new_word', 'Disk, although S3 was selected: the build could not be stored (a_new_word)'],
  [null, null, null],
  [undefined, undefined, null],
])('says %s with %s as %s', (place, why, words) => {
  expect(keptIn(place, why)).toBe(words);
});

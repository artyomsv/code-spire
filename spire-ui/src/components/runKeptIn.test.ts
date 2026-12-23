import { expect, it } from 'vitest';
import { keptIn } from './runKeptIn';

it.each([
  ['STORE', null, 'S3 build store, and a copy on disk'],
  ['DISK', null, 'Disk'],
  ['DISK', 'not_supported', 'Disk, although S3 was selected: this run worker does not put builds in a build store yet'],
  ['DISK', 'keys_unreadable', 'Disk, although S3 was selected: the saved keys of the store could not be read'],
  ['DISK', 'bundle_not_proved', 'Disk, although S3 was selected: the build could not be proved to be whole in one file'],
  ['DISK', 'address_refused', 'Disk, although S3 was selected: the store address leads to a place that is not allowed'],
  ['DISK', 'wrong_size', 'Disk, although S3 was selected: the store has a file of another size'],
  ['DISK', 'a_new_word', 'Disk, although S3 was selected: the build could not be stored (a_new_word)'],
  [null, null, null],
  [undefined, undefined, null],
])('says %s with %s as %s', (place, why, words) => {
  expect(keptIn(place, why)).toBe(words);
});

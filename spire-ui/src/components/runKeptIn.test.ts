import { expect, it } from 'vitest';
import { keptIn } from './runKeptIn';

it.each([
  ['STORE', null, 'S3 build store'],
  ['DISK', null, 'Disk'],
  ['DISK', 'not_supported', 'Disk, although S3 was selected: this run worker does not put builds in a build store'],
  ['DISK', 'keys_unreadable', 'Disk, although S3 was selected: the saved keys of the store could not be read'],
  ['DISK', 'bundle_not_proved', 'Disk, although S3 was selected: the build could not be proved to be whole in one file'],
  ['DISK', 'address_refused', 'Disk, although S3 was selected: the store address leads to a place that is not allowed'],
  ['DISK', 'wrong_size', 'Disk, although S3 was selected: the store has a file of another size'],
  ['DISK', 'a_new_word', 'Disk, although S3 was selected: the build could not be stored (a_new_word)'],
  [null, null, null],
  [undefined, undefined, null],
])('says %s with %s as %s', (heldIn, heldWhy, words) => {
  expect(keptIn({ heldIn, heldWhy })).toBe(words);
});

it('names the host of the disk, and no host for a store or when the worker named only its kind', () => {
  expect(keptIn({ heldIn: 'DISK', heldHost: 'docker:TEST-a' })).toBe('Disk of the host docker:TEST-a');
  expect(keptIn({ heldIn: 'DISK', heldWhy: 'tls', heldHost: 'docker:TEST-a' }))
    .toBe('Disk of the host docker:TEST-a, although S3 was selected: the secure connection to the store failed');
  expect(keptIn({ heldIn: 'DISK', heldHost: 'docker' })).toBe('Disk');
  expect(keptIn({ heldIn: 'STORE', heldHost: 'docker:TEST-a' })).toBe('S3 build store');
});

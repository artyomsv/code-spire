const CAUSES: Record<string, string> = {
  keys_unreadable: 'the saved keys of the store could not be read',
  not_supported: 'this run worker does not put builds in a build store yet',
  not_said: 'this run worker is older than the build store',
  store_unreadable: 'the run worker could not open the store settings that it was sent',
  no_report: 'the upload ended and did not say how',
  not_confirmed: 'the store did not confirm the upload',
  wrong_size: 'the store has a file of another size',
  misconfigured: 'the run worker sent settings that the upload could not use',
  bundle_missing: 'the file of the build was not there when the upload began',
  bundle_too_large: 'the build is larger than a build may be',
  no_time: 'the upload took too long',
  unreachable: 'the store did not answer',
  bundle_not_proved: 'the build could not be proved to be whole in one file',
  address_refused: 'the store address leads to a place that is not allowed',
  tls: 'the secure connection to the store failed',
  access_denied: 'the store refused the keys',
  no_such_bucket: 'the store has no bucket with this name',
};

/**
 * Where a build was kept when it finished, in words. Nothing updates it later: a build that is no longer needed is deleted
 * from there. Null while the build is not finished, for a plan step that committed nothing, and for a server that does not
 * say.
 */
export function keptIn(place: string | null | undefined, why: string | null | undefined): string | null {
  if (!place) return null;
  if (place === 'STORE') return 'S3 build store, and a copy on disk';
  if (!why) return 'Disk';
  return `Disk, although S3 was selected: ${CAUSES[why] ?? `the build could not be stored (${why})`}`;
}

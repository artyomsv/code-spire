const CAUSES: Record<string, string> = {
  not_supported: 'this run worker does not put builds in a build store yet',
  not_said: 'this run worker is older than the build store',
  store_unreadable: 'the run worker could not open the store settings that it was sent',
  no_report: 'the upload ended and did not say how',
  not_confirmed: 'the store did not confirm the upload',
  no_time: 'the upload took too long',
  unreachable: 'the store did not answer',
  tls: 'the secure connection to the store failed',
  access_denied: 'the store refused the keys',
  no_such_bucket: 'the store has no bucket with this name',
};

/** Where a finished build is kept, in words. Null while the build is not finished, and for a server that does not say. */
export function keptIn(place: string | null | undefined, why: string | null | undefined): string | null {
  if (!place) return null;
  if (place === 'STORE') return 'S3 build store';
  if (!why) return 'Disk';
  return `Disk, although S3 was selected: ${CAUSES[why] ?? `the build could not be stored (${why})`}`;
}

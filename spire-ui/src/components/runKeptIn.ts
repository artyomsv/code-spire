import type { RunPublication } from '../runPublication';

const CAUSES: Record<string, string> = {
  keys_unreadable: 'the saved keys of the store could not be read',
  not_supported: 'this run worker does not put builds in a build store',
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
 * Where a build was kept when it finished, in words. Disk or store stays as it was then, also when the build is deleted from
 * there later. Only the name of the host can change: a run worker that finds the disk under another name corrects it. Null while the build is not finished, for a plan step that committed nothing, and for a server that does not
 * say. The host is named only when it is one host: without a name after the colon it is every host of a kind.
 */
export function keptIn({ heldIn, heldWhy, heldHost }: Pick<RunPublication, 'heldIn' | 'heldWhy' | 'heldHost'>): string | null {
  if (!heldIn) return null;
  if (heldIn === 'STORE') return 'S3 build store';
  const disk = heldHost?.includes(':') ? `Disk of the host ${heldHost}` : 'Disk';
  if (!heldWhy) return disk;
  return `${disk}, although S3 was selected: ${CAUSES[heldWhy] ?? `the build could not be stored (${heldWhy})`}`;
}

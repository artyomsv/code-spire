import { TriangleAlert } from 'lucide-react';
import type { CheckLogNotice } from './workPreparationApi';

const KIB = 1024;
const MIB = KIB * KIB;
/** The most of one log the server reads, whatever the limit (BodyTail.MAX_READ_BYTES). */
const MOST_READ_MIB = 16;
/** The highest limit the server takes (CheckLogLimit.MAX_KIB). */
const MAX_LIMIT_KIB = 4096;

function size(bytes: number | null): string {
  if (bytes === null) return `over ${MOST_READ_MIB} MiB; its exact size is not known`;
  return bytes < MIB ? `${Math.ceil(bytes / KIB)} KiB` : `${(bytes / MIB).toFixed(1)} MiB`;
}

/** What the length means for this read, and what helps: a higher limit only where the server takes one. */
function advice({ limitKib, oversized, largestBytes }: CheckLogNotice): string {
  const unread = largestBytes === null || largestBytes > MOST_READ_MIB * MIB;
  if (unread && oversized === 1)
    return `The factory could not use this log, because it is over ${MOST_READ_MIB} MiB. Open the job to see its error.`;
  const missed = 'The factory read only the end of a long log, so it can miss an error.';
  const next = limitKib < MAX_LIMIT_KIB ? 'An administrator can raise the limit in Settings → General.'
    : 'This is the highest limit. Open the job to see its error.';
  return `${missed} ${next}${unread ? ` A log over ${MOST_READ_MIB} MiB is not used at any limit.` : ''}`;
}

/** The latest failed checks had logs longer than the CI log limit, so an error can be in a part nobody read. */
export default function CheckLogWarning({ notice }: { notice: CheckLogNotice }) {
  return <p className="factory-note" role="status">
    <TriangleAlert size={14} aria-hidden="true" />{' '}
    {notice.oversized} of {notice.logs} CI job logs on <code>{notice.head.slice(0, 7)}</code>{' '}
    {notice.oversized === 1 ? 'is' : 'are'} longer than the CI log limit of {notice.limitKib} KiB.
    {' '}The largest is {size(notice.largestBytes)}. {advice(notice)}
  </p>;
}

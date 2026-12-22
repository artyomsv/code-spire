import { TriangleAlert } from 'lucide-react';
import type { CheckLogNotice } from './workPreparationApi';

const KIB = 1024;
const MIB = KIB * KIB;
/** The most of one log the server reads, whatever the limit (GitHubClient.MAX_TAIL_READ_BYTES). */
const MOST_READ_MIB = 16;

function size(bytes: number): string {
  return bytes < MIB ? `${Math.ceil(bytes / KIB)} KiB` : `${(bytes / MIB).toFixed(1)} MiB`;
}

/** The latest failed checks had logs longer than the CI log limit, so an error can be in a part nobody read. */
export default function CheckLogWarning({ notice }: { notice: CheckLogNotice }) {
  const { largestBytes: largest } = notice;
  const unread = largest === null || largest > MOST_READ_MIB * MIB;
  return <p className="factory-note" role="status">
    <TriangleAlert size={14} aria-hidden="true" />{' '}
    {notice.oversized} of {notice.logs} CI job logs on <code>{notice.head.slice(0, 7)}</code>{' '}
    {notice.oversized === 1 ? 'is' : 'are'} longer than the CI log limit of {notice.limitKib} KiB.
    {' '}The largest is {largest === null ? `over ${MOST_READ_MIB} MiB; its exact size is not known` : size(largest)}.
    {' '}The factory read only the end of a long log, so it can miss an error.
    {' '}An administrator can raise the limit in Settings → General.
    {unread && <> A log over {MOST_READ_MIB} MiB is not used at any limit.</>}
  </p>;
}

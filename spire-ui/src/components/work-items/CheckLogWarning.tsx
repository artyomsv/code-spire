import { TriangleAlert } from 'lucide-react';
import { MAX_CHECK_LOG_KIB } from '../../checkLogLimitApi';
import type { CheckLogNotice } from './workPreparationApi';

const KIB = 1024;
const MIB = KIB * KIB;

function size(bytes: number | null): string {
  if (bytes === null) return 'The largest size is unknown.';
  const measured = bytes < MIB ? `${Math.ceil(bytes / KIB)} KiB` : `${(bytes / MIB).toFixed(1)} MiB`;
  return `The largest is ${measured}.`;
}

/** What the length means for this read, and what helps: a higher limit only where the server takes one. */
function advice({ limitKib }: CheckLogNotice): string {
  return limitKib < MAX_CHECK_LOG_KIB ? 'An administrator can raise the limit in Settings → General.'
    : 'This is the highest limit. Open the job to see its error.';
}

/** The latest failed checks had logs longer than the CI log limit, so an error can be in a part nobody read. */
export default function CheckLogWarning({ notice }: { notice: CheckLogNotice }) {
  return <p className="factory-note" role="status">
    <TriangleAlert size={14} aria-hidden="true" />{' '}
    {notice.oversized} of {notice.logs} CI job logs on <code>{notice.head.slice(0, 7)}</code>{' '}
    reached the CI log limit of {notice.limitKib} KiB.
    {' '}{size(notice.largestBytes)} Partial results may omit failures.
    New repairs scan from the start and keep only confirmed failed steps if the scan stops early. {advice(notice)}
  </p>;
}

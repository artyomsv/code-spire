import { useEffect, useState } from 'react';
import { formatEventTime } from '../../format';

const OLD_AFTER_MS = 10 * 60_000;

/** Whether the read is older than 10 minutes. It becomes true by itself while the page stays open. */
function useIsOld(readAt: string): boolean {
  const oldAt = Date.parse(readAt) + OLD_AFTER_MS;
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const wait = oldAt - Date.now();
    if (wait < 0) { setNow(Date.now()); return undefined; }
    const timer = setTimeout(() => setNow(Date.now()), wait + 1);
    return () => clearTimeout(timer);
  }, [oldAt]);
  return now > oldAt;
}

/** When the facts of the card were read. Only those of an open pull request can still change. */
export default function PullRequestReadTime({ readAt, isOpen }: { readAt: string; isOpen: boolean }) {
  const isOld = useIsOld(readAt);
  return <p className="prov-sub">Read {formatEventTime(readAt)}.{isOpen && isOld && ' These facts can be old.'}</p>;
}

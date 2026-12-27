import { useQuery } from '@tanstack/react-query';
import { getFactoryQueue } from './factoryQueueApi';
import { slotsText } from './workQueue';
import { workKeys } from './workQueries';

/**
 * How full the build slots are, for the head of the list. Nothing when no run worker ever reported. After a failed read
 * it says so and drops the numbers: an old count would read as the present one.
 */
export default function BuildSlots() {
  const queue = useQuery({ queryKey: workKeys.queue(), queryFn: getFactoryQueue });
  if (queue.error) return <span className="chip warn" title={String(queue.error)}>Build slots could not be read</span>;
  const text = queue.data ? slotsText(queue.data) : null;
  return text ? <span className="prov-sub">{text}</span> : null;
}

import type { WorkItemDetail } from '../../api';
import { actorLabel } from '../actorsApi';

/**
 * A recorded subject as the person it names: an operator by the name they signed in with, a forge person by handle,
 * otherwise the id itself, so the record stays readable for an operator never seen on this dashboard.
 */
export function personName(item: Pick<WorkItemDetail, 'operators' | 'people'>, subject: string | null | undefined): string {
  if (!subject) return 'an unknown actor';
  const operator = item.operators?.find(candidate => candidate.subject === subject);
  if (operator) return operator.displayName || operator.username || subject;
  const person = item.people?.find(candidate => candidate.providerUserId === subject);
  return person ? actorLabel(person) : subject;
}

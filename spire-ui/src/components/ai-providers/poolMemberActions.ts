import { deleteHarnessCredential } from '../../api';
import { done, type Outcome } from './useActionRunner';

/** Deletes a switched-off key or seat. The server keeps the name of one that a run used, and erases its secret. */
export async function deletePoolMember({ id, label }: { id: string; label: string }): Promise<Outcome> {
  return (await deleteHarnessCredential(id)) === 'ERASED'
    ? done(`${label} is deleted. Runs that used it still show its name; its secret is erased.`)
    : done(`${label} is deleted.`);
}

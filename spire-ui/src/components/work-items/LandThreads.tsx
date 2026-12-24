import type { LandThread } from '../../api';

/** The threads approving resolves (artyomsv/code-spire#655): the finding stays open in the review, so this says so. Only an
 * approval in the dashboard covers them: the ticket and the pull request do not show the list. */
export default function LandThreads({ threads }: { threads: LandThread[] | null | undefined }) {
  if (!threads) return <p className="prov-note">The open review threads were not recorded for this decision, so approving resolves none.</p>;
  if (threads.length === 0) return <p className="prov-note">No open review thread will be resolved.</p>;
  return <>
    <p>Approving also replies on {threads.length === 1 ? 'this review thread' : `these ${threads.length} review threads`} and resolves {threads.length === 1 ? 'it' : 'them'} before the merge.
      The findings do not block approval and stay open in the review. A thread stays open if a person replies last, and one that is already resolved on GitHub stays as it is.</p>
    <ul>{threads.map(thread => <li key={thread.ref}><code>{thread.loc}</code> · {thread.severity.toLowerCase()}{thread.document && ', in a document'}</li>)}</ul>
  </>;
}

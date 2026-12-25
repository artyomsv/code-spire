import type { LandBlock, LandBlockRule, LandBlocks as Blocks } from '../../api';
import { safeHttpUrl } from '../../render';

const plural = (count: number, one: string, many: string) => (count === 1 ? one : many);

/** What holds the merge, in words. `required` is false when GitHub did not say that the branch demands it. */
function blockSentence(block: LandBlock): string {
  const count = block.have ?? 0;
  switch (block.rule) {
    case 'UNRESOLVED_THREADS': return block.required
      ? `${count} review ${plural(count, 'thread is', 'threads are')} not resolved, and the branch requires every thread resolved.`
      : `${count} review ${plural(count, 'thread is', 'threads are')} not resolved. The branch may require that.`;
    case 'CHANGES_REQUESTED': return 'A reviewer asked for changes and has not taken that back.';
    case 'MISSING_APPROVAL': return block.need == null
      ? 'An approving review is missing.' : `An approving review is missing: ${count} of ${block.need}.`;
    case 'CODE_OWNER': return block.required ? 'A code owner has not approved.' : 'A code owner may still have to approve.';
    case 'REQUIRED_CHECK': return 'A required check has not passed.';
    case 'BRANCH_RULES': return 'The branch has other rules, and it is not known whether this pull request meets them.';
    default: return `GitHub named a rule this screen does not know: ${String(block.rule)}.`;
  }
}

const UNREAD: Record<LandBlockRule, string> = {
  UNRESOLVED_THREADS: 'the review threads', CHANGES_REQUESTED: 'the requested changes', MISSING_APPROVAL: 'the approvals',
  CODE_OWNER: 'which code owner is missing', REQUIRED_CHECK: 'the required checks', BRANCH_RULES: 'the rules of the branch',
};

/** One thread, person or check the rule waits for, linked when GitHub gave an address. */
function Item({ name, url }: { name: string; url: string | null }) {
  const link = safeHttpUrl(url ?? undefined);
  return <li>{link ? <a href={link} target="_blank" rel="noopener noreferrer">{name}</a> : name}</li>;
}

/** Why GitHub did not merge (artyomsv/code-spire#655): each rule found, and each that could not be read, never taken for met. */
export default function LandBlocks({ blocks }: { blocks: Blocks }) {
  const known = blocks.found.some(block => block.required);
  return <section aria-label="What blocks the merge">
    {!known && <p className="factory-note">GitHub blocks the merge, and the cause is not known for certain. Open the pull request to see it.</p>}
    {blocks.found.map(block => <div key={block.rule} className="factory-note">
      <p>{blockSentence(block)}</p>
      {block.items.length > 0 && <ul>{block.items.map((item, index) => <Item key={`${item.name}-${index}`} name={item.name} url={item.url} />)}</ul>}
      {block.rule === 'UNRESOLVED_THREADS' && (block.have ?? 0) > block.items.length && <p>{(block.have ?? 0) - block.items.length} more on the pull request.</p>}
    </div>)}
    {blocks.unread.length > 0 && <p className="factory-note">Could not be read: {blocks.unread.map(rule => UNREAD[rule] ?? rule).join(', ')}.</p>}
  </section>;
}

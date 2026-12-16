import type { ReviewSummary } from '../api';

/** A self-labelling list row (TEST-* throughout): it can never be mistaken for a real review. */
export function reviewSummary(over: Partial<ReviewSummary> = {}): ReviewSummary {
  return {
    id: 'review::TEST-WS/TEST-REPO#1',
    workspace: 'TEST-WS',
    slug: 'TEST-REPO',
    repo: 'TEST-REPO',
    pr: 1,
    title: 'TEST review',
    author: 'TEST-USER',
    authorId: 'TEST-1',
    branch: 'TEST-BRANCH',
    base: 'TEST-BASE',
    sha: 'TESTSHA00000',
    htmlUrl: 'https://example.invalid/pr/1',
    providerType: 'github',
    prState: 'OPEN',
    status: 'completed',
    stage: 6,
    findings: 0,
    blockerCount: 0,
    carriedOverFindings: 0,
    costMillicents: 0,
    model: '',
    llmType: '',
    updatedAt: '1970-01-01T00:00:00Z',
    unpricedCalls: 0,
    archivedAt: null,
    degraded: false,
    ...over,
  };
}

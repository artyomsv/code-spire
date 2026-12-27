import type { ResumeEffect, ResumePreview } from '../components/work-items/resumeApi';

/** The four facts of one option, in the server's order. */
export function effects(plan: string, steps: string, pull: string, next: string, kind: ResumeEffect['kind'] = 'REMOVE'): ResumeEffect[] {
  return [{ aspect: 'PLAN', kind, text: plan }, { aspect: 'STEPS', kind, text: steps },
    { aspect: 'PULL_REQUEST', kind, text: pull }, { aspect: 'NEXT', kind: 'NEXT', text: next }];
}

export function reviewPreview(revision = 1): ResumePreview {
  const head = 'a'.repeat(40);
  const base = 'c'.repeat(40);
  return {
    revision, binding: 'TEST-preview', generation: 1, phase: 'review',
    targets: {
      pullRequest: { number: 901, url: 'https://forge.example.test/pulls/901' },
      recordedHead: 'b'.repeat(40), workBranch: { name: 'TEST-work', head }, configuredBase: { name: 'main', head: base },
      preparedBase: { name: 'main', head: base }, preparedCommit: base,
    },
    runs: { spent: 4, maxRunsPerItem: 4, remaining: 0 },
    repairs: { spent: 2, maximum: 15 },
    costNote: 'Plan retries use build runs. Pull request fixes use repairs (2 of 15 spent). Both counts carry across generations.',
    choices: [
      { choice: 'CONTINUE', label: 'Continue', generation: 1, startHead: head,
        consequence: 'Keep drafts, completed steps and the open pull request. Request fresh review.',
        effects: effects('Stay approved', 'Stay finished', 'Stays open', 'A new review', 'KEEP'),
        builds: { immediate: 0, minimum: 0, shortfall: false }, available: true, refusals: [] },
      { choice: 'BACK_TO_PLAN', label: 'Go back to the plan decision', generation: 2, startHead: base,
        consequence: 'Clear checkpoints. Close the old pull request and keep the branch.',
        effects: effects('Approve again', 'Cleared', 'Closed, branch stays', 'Step 1 on a new branch'),
        builds: { immediate: 0, minimum: 4, shortfall: true }, available: false, refusals: ['maxRunsPerItem'] },
      { choice: 'START_OVER', label: 'Start over', generation: 2, startHead: base,
        consequence: 'Discard approvals and redraft from the ticket.',
        effects: effects('Discarded', 'Cleared', 'Closed, branch stays', 'A new specification'),
        builds: { immediate: 0, minimum: null, shortfall: false }, available: false, refusals: ['resume_choice_not_supported'] },
    ],
  };
}

export function prepared(): NonNullable<import('../api').WorkItemDetail['preparation']> {
  const artifact = (key: string) => ({ sha256: key.repeat(64).slice(0, 64), location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST-project', issueId: key }, issueKey: key, link: `https://TEST.example/${key}` } });
  return { specification: artifact('71'), plan: artifact('72'), baseBranch: 'main', baseCommit: 'c'.repeat(40), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-operator' };
}

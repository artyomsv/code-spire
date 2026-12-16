import { describe, expect, it } from 'vitest';
import { webhookSetupGuide, webhookTargetHelp } from './webhookSetup';

describe('webhookSetupGuide', () => {
  it('returns GitHub steps including its three event types', () => {
    const guide = webhookSetupGuide('github');
    expect(guide?.providerLabel).toBe('GitHub');
    const events = (guide?.steps ?? []).flatMap((s) => s.events ?? []);
    expect(events).toEqual(
      expect.arrayContaining(['Pull requests', 'Issue comments', 'Pull request review comments']),
    );
  });

  it('asks GitHub for a JSON body as its own step, with the value to copy', () => {
    const steps = webhookSetupGuide('github')!.steps;
    const contentType = steps.find((s) => s.values);
    expect(contentType?.title).toMatch(/Content type/);
    expect(contentType?.values).toEqual(['application/json']);
  });

  it('returns GitLab merge-request + comments triggers', () => {
    const events = (webhookSetupGuide('gitlab')?.steps ?? []).flatMap((s) => s.events ?? []);
    expect(events).toEqual(expect.arrayContaining(['Merge request events', 'Comments']));
  });

  it('returns Bitbucket pull-request triggers', () => {
    const events = (webhookSetupGuide('bitbucket-cloud')?.steps ?? []).flatMap((s) => s.events ?? []);
    expect(events).toEqual(
      expect.arrayContaining(['Created', 'Updated', 'Comment created', 'Merged', 'Declined']),
    );
  });

  it('gives every step a non-empty title', () => {
    for (const providerType of ['github', 'gitlab', 'bitbucket-cloud']) {
      for (const step of webhookSetupGuide(providerType)!.steps) {
        expect(step.title.length).toBeGreaterThan(0);
      }
    }
  });

  it('returns null for a provider without a guide', () => {
    expect(webhookSetupGuide('bitbucket-dc')).toBeNull();
    expect(webhookSetupGuide('')).toBeNull();
  });
});

describe('webhookTargetHelp', () => {
  it('gives provider-specific examples for repo scope', () => {
    expect(webhookTargetHelp('github', 'repo').placeholder).toBe('octocat/hello-world');
    expect(webhookTargetHelp('gitlab', 'repo').placeholder).toBe('my-team/api');
    expect(webhookTargetHelp('bitbucket-cloud', 'repo').placeholder).toBe('my-workspace/api');
  });

  it('warns that nested GitLab groups need org scope', () => {
    expect(webhookTargetHelp('gitlab', 'repo').hint).toMatch(/nested|subgroup|top-level group/i);
  });

  it('names the right container for org scope', () => {
    expect(webhookTargetHelp('github', 'org').hint).toMatch(/organization|user/i);
    expect(webhookTargetHelp('gitlab', 'org').hint).toMatch(/group/i);
    expect(webhookTargetHelp('bitbucket-cloud', 'org').hint).toMatch(/workspace/i);
  });

  it('falls back to generic help for an unknown provider', () => {
    expect(webhookTargetHelp('bitbucket-dc', 'repo').placeholder).toBe('owner/repo');
    expect(webhookTargetHelp('', 'org').placeholder).toBe('owner');
  });
});

describe('webhookSetupGuide per webhook kind', () => {
  const events = (providerType: string, kind: 'REVIEWER' | 'FACTORY' | 'ISSUE') =>
    (webhookSetupGuide(providerType, kind)?.steps ?? []).flatMap((s) => s.events ?? []);

  it('defaults to the reviewer events', () => {
    expect(webhookSetupGuide('github')).toEqual(webhookSetupGuide('github', 'REVIEWER'));
  });

  it('lists what the GitHub factory hook must send: pushes, pull requests, reviews and comments', () => {
    expect(events('github', 'FACTORY')).toEqual(
      ['Pushes', 'Pull requests', 'Pull request reviews', 'Pull request review comments', 'Issue comments'],
    );
  });

  // Review waits for CI (V121): the reviewer hook also wakes reviews waiting for a commit's checks.
  it('lists check suites and statuses for the GitHub reviewer hook', () => {
    expect(events('github', 'REVIEWER')).toEqual(
      ['Pull requests', 'Issue comments', 'Pull request review comments', 'Check suites', 'Check runs', 'Statuses'],
    );
  });

  it('lists only issues and issue comments for the GitHub issue hook', () => {
    expect(events('github', 'ISSUE')).toEqual(['Issues', 'Issue comments']);
  });

  it('lists the GitLab triggers per kind', () => {
    expect(events('gitlab', 'FACTORY')).toEqual(['Push events', 'Merge request events', 'Comments']);
    expect(events('gitlab', 'ISSUE')).toEqual(['Work item events (Issues events on older GitLab)', 'Comments']);
  });

  it('lists the Bitbucket factory triggers per section and has no issue hook', () => {
    const steps = webhookSetupGuide('bitbucket-cloud', 'FACTORY')!.steps.filter((s) => s.events);
    expect(steps.map((s) => s.title)).toEqual(['Under Triggers → Repository, enable:', 'Under Triggers → Pull request, enable:']);
    expect(steps[0].events).toEqual(['Push']);
    expect(steps[1].events).toEqual(['Updated', 'Merged', 'Declined', 'Comment created', 'Approved', 'Approval removed']);
    expect(webhookSetupGuide('bitbucket-cloud', 'ISSUE')).toBeNull();
  });

  it('ends with a check that fits the kind, not the reviewer', () => {
    const last = (providerType: string, kind: 'REVIEWER' | 'FACTORY' | 'ISSUE') => {
      const steps = webhookSetupGuide(providerType, kind)!.steps;
      return steps[steps.length - 1].detail ?? '';
    };
    expect(last('gitlab', 'ISSUE')).toMatch(/Test → Work item events/);
    expect(last('gitlab', 'ISSUE')).toMatch(/Issues events/);
    expect(last('gitlab', 'REVIEWER')).toMatch(/Test → Merge request events/);
    expect(last('bitbucket-cloud', 'FACTORY')).not.toMatch(/review/i);
    expect(last('bitbucket-cloud', 'REVIEWER')).toMatch(/first review/);
  });

  it('keeps the portal steps and the ping check for every kind', () => {
    for (const kind of ['REVIEWER', 'FACTORY', 'ISSUE'] as const) {
      const steps = webhookSetupGuide('github', kind)!.steps;
      expect(steps[0].title).toMatch(/Settings → Webhooks → Add webhook/);
      const last = steps[steps.length - 1];
      expect(last.title).toBe('Add webhook');
      expect(last.detail).toMatch(/ping.*204/);
    }
  });
});

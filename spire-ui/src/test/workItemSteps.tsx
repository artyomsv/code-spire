import { screen, within } from '@testing-library/react';
import WorkItemSteps from '../components/work-items/WorkItemSteps';
import { JOURNEY } from '../components/work-items/workJourney';

export type StepItem = Parameters<typeof WorkItemSteps>[0]['item'];

/** An item that has done nothing yet; a test adds what it is about. */
export const BARE_ITEM: StepItem = { id: 'TEST-item', issueKey: '1', trackerUrl: 'https://TEST.example/1', repositoryId: 'TEST-repository', generation: 1,
  phase: 'intake', workflowStatus: 'active', reason: 'phase_started', effectiveModes: {}, profile: null, appliedLabels: [], ignoredLabels: [], events: [], gate: null };

/** Every step of an item, each as the page shows it when it is the open one. */
export function AllSteps({ item }: { item: StepItem }) {
  return <>{JOURNEY.map(phase => <WorkItemSteps key={phase} item={item} open={phase} />)}</>;
}

const named = (name: string) => (accessible: string) => /^Step \d: (.*)$/.exec(accessible)?.[1] === name;

/** The queries of one step, by the name a person reads. */
export const step = (name: string) => within(screen.getByRole('region', { name: named(name) }));

import { screen, within } from '@testing-library/react';
import WorkItemSteps from '../components/work-items/WorkItemSteps';
import { JOURNEY } from '../components/work-items/workJourney';

export type StepItem = Parameters<typeof WorkItemSteps>[0]['item'];

/** Every step of an item, each as the page shows it when it is the open one. */
export function AllSteps({ item }: { item: StepItem }) {
  return <>{JOURNEY.map(phase => <WorkItemSteps key={phase} item={item} open={phase} />)}</>;
}

const named = (name: string) => (accessible: string) => /^Step \d: (.*)$/.exec(accessible)?.[1] === name;

/** The queries of one step, by the name a person reads. */
export const step = (name: string) => within(screen.getByRole('region', { name: named(name) }));

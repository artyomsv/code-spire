import type { StepItem } from './StepEvidence';
import BuildRuns, { RunLink } from './BuildRuns';
import { firstRepairAt, groupRuns } from './runGroups';
import StepRows from './StepRows';
import { usePlanRows } from './usePlanRows';
import { useReviewFixes } from './useReviewFixes';
import { queuePlace } from './workQueue';
import { workReason } from './workReasons';

type Dispatch = NonNullable<StepItem['builds']>[number];

/** A build that no run of the table stands for, or that carries a reason of its own, a refusal for example. */
function Dispatches({ builds }: { builds: Dispatch[] }) {
  if (builds.length === 0) return null;
  return <ul className="factory-runs" aria-label="Build dispatches">{builds.map(build => <li key={build.attemptId}>
    {build.runId ? <RunLink runId={build.runId} /> : build.state.toLowerCase() === 'pending' ? 'Build dispatch pending' : 'Build dispatch without a run'} · {build.state}
    {build.reason && <> · {workReason(build.reason)}</>}
  </li>)}</ul>;
}

function BuiltCommit({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  if (!execution || execution.build.generation !== item.generation) return null;
  const standing = item.pushObservedAfterStop ? ' · push confirmed after Stop' : ' · held, not pushed';
  return <p className="factory-note">Built commit <code>{execution.head}</code>{execution.pullRequest ? '' : standing}</p>;
}

/** The Build step: every run of the item, then what the agent decided at each step of the plan. */
export default function BuildEvidence({ item }: { item: StepItem }) {
  const { rows, problem } = usePlanRows(item);
  const { data, error } = useReviewFixes(item);
  const runs = item.costs?.runs ?? [];
  const groups = groupRuns({ runs, generation: item.generation, steps: rows, rounds: data?.rounds ?? [],
    repairsFrom: firstRepairAt(item.events, item.generation) });
  const dispatches = (item.builds ?? []).filter(build => build.generation === item.generation
    && (build.reason !== null || !runs.some(run => run.runId === build.runId)));
  return <>
    {groups.length === 0 && dispatches.length === 0 && <p className="factory-note">No run yet.</p>}
    {error && <p className="prov-error" role="alert">The repair rounds could not be read{data ? ' again, so they can be old' : ', so a repair does not name its round'}: {error.message}</p>}
    <BuildRuns groups={groups} />
    <Dispatches builds={dispatches} />
    <BuiltCommit item={item} />
    {problem && <p className="factory-note">{problem}</p>}
    {rows.length > 0 && <h4 className="sub-head">What the agent decided</h4>}
    <StepRows rows={rows} isWaiting={queuePlace(item) !== null} />
  </>;
}

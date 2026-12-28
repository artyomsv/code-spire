import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import type { ProviderView, WebhookRepoView } from '../../../api';
import type { Repository } from '../repositoriesApi';
import * as sourcesApi from '../../work-items/workSourcesApi';
import * as policyApi from '../../work-items/workPolicyApi';
import { readiness } from './factoryModel';
import FactoryOutcome from './FactoryOutcome';
import SourceStep from './SourceStep';
import PeopleStep from './PeopleStep';
import { CeilingStep, LabelsStep } from './PolicySteps';
import BuildStep from './BuildStep';
import { buildDefaults, buildDefaultsKey, type BuildDefaults } from './buildDefaultsApi';
import InternetStep from './InternetStep';
import { agentInternet, agentInternetKey, type AgentInternetSetting } from './agentInternetApi';
import LandStep from './LandStep';
import { landSettings, landSettingsKey, type LandSettings } from './landSettingsApi';
import FixStep from './FixStep';
import FixStepUnread from './FixStepUnread';
import { fixSettings, fixSettingsKey } from './fixSettingsApi';
import { policyKeys } from '../../work-items/workQueries';
import { invalidateLive } from '../../../liveCache';

interface Props {
  repository: Repository;
  accounts: ProviderView[];
  /** The step whose form is open at first, for a link that asks for it. */
  openAt?: string | null;
  webhooks: { hooks: WebhookRepoView[]; unavailable: boolean; changed: (hooks: WebhookRepoView[]) => void };
}

interface Loaded { sources: sourcesApi.WorkSource[]; profiles: policyApi.Profile[]; policy: policyApi.Policy; build: BuildDefaults; internet: AgentInternetSetting; land: LandSettings }

/**
 * Everything that lets a ticket start work on one repository, in the order it has to exist. Each part
 * used to be its own screen, and an operator could set all of them without seeing how they combine;
 * here the combination is stated first and every part is changed where it is shown.
 */
export default function RepositoryFactory({ repository, accounts, openAt = null, webhooks }: Props) {
  const client = useQueryClient();
  const [notice, setNotice] = useState('');
  const [open, setOpen] = useState<string | null>(openAt);
  // Keys shared with the repositories list, the profiles screen and the preparation form: a save here reaches them all.
  // Each is per repository except the sources, one list for every repository, filtered below. The /fix read is re-read
  // with the others, because what it lacks is mostly the build setup, saved three steps above it.
  const keys = [sourcesApi.workSourcesKey, policyKeys.profiles(), policyKeys.policy(repository.id), buildDefaultsKey(repository.id),
    agentInternetKey(repository.id), landSettingsKey(repository.id), fixSettingsKey(repository.id)];
  const sourcesRead = useQuery({ queryKey: sourcesApi.workSourcesKey, queryFn: () => sourcesApi.fetchWorkSources() });
  const profilesRead = useQuery({ queryKey: policyKeys.profiles(), queryFn: () => policyApi.profiles() });
  const policyRead = useQuery({ queryKey: policyKeys.policy(repository.id), queryFn: () => policyApi.policy(repository.id) });
  const buildRead = useQuery({ queryKey: buildDefaultsKey(repository.id), queryFn: () => buildDefaults(repository.id) });
  const internetRead = useQuery({ queryKey: agentInternetKey(repository.id), queryFn: () => agentInternet(repository.id) });
  const landRead = useQuery({ queryKey: landSettingsKey(repository.id), queryFn: () => landSettings(repository.id) });
  const fixRead = useQuery({ queryKey: fixSettingsKey(repository.id), queryFn: () => fixSettings(repository.id) });
  const failure = sourcesRead.error ?? profilesRead.error ?? policyRead.error ?? buildRead.error ?? internetRead.error ?? landRead.error
    // Before its first answer the /fix step says it itself: nothing in the other steps needs that answer.
    ?? (fixRead.data === undefined ? null : fixRead.error);
  const error = failure ? String(failure) : '';
  // Shown once all six answered. A re-read that fails afterwards keeps them on screen and says so above them.
  const data: Loaded | null = sourcesRead.data !== undefined && profilesRead.data !== undefined && policyRead.data !== undefined
    && buildRead.data !== undefined && internetRead.data !== undefined && landRead.data !== undefined
    ? { sources: sourcesRead.data.filter(source => source.repositoryId === repository.id), profiles: profilesRead.data,
      policy: policyRead.data, build: buildRead.data, internet: internetRead.data, land: landRead.data } : null;

  const reload = () => { for (const queryKey of keys) invalidateLive(client, queryKey); };
  const changed = (message?: string) => { setOpen(null); setNotice(message ?? ''); reload(); };
  const openStep = (next: string | null) => { setNotice(''); setOpen(next); };
  if (!data) return error ? <p className="prov-error" role="alert">{error}</p> : <p className="factory-note">Loading factory setup…</p>;

  const shared = { open, setOpen: openStep, changed };
  // Keyed by revision: a form opened after a save must start from what was saved, not what was typed before.
  const policyKey = `${data.policy.revision}:${data.profiles.length}`;
  return <div className="factory">
    {error && <p className="prov-error" role="alert">{error}</p>}
    <FactoryOutcome ready={readiness(data.sources, data.policy)} sources={data.sources} policy={data.policy} build={data.build} />
    {notice && <p className="factory-note" role="status">{notice}</p>}
    <ol className="factory-steps">
      <SourceStep repository={repository} sources={data.sources} accounts={accounts} webhooks={webhooks} {...shared} />
      <PeopleStep sources={data.sources} {...shared} />
      <CeilingStep key={`ceiling:${policyKey}`} repositoryId={repository.id} policy={data.policy} profiles={data.profiles} reload={reload} {...shared} />
      <LabelsStep key={`labels:${policyKey}`} repositoryId={repository.id} policy={data.policy} profiles={data.profiles} reload={reload} {...shared} />
      <BuildStep key={`build:${data.build.revision}`} repositoryId={repository.id} defaults={data.build} reload={reload} {...shared} />
      <InternetStep key={`internet:${data.internet.revision}`} repositoryId={repository.id} setting={data.internet} reload={reload} {...shared} />
      <LandStep key={`land:${data.land.revision}`} repositoryId={repository.id} settings={data.land} reload={reload} {...shared} />
      {fixRead.data === undefined ? <FixStepUnread repositoryId={repository.id} failure={fixRead.error} />
        : <FixStep key={`fix:${fixRead.data.revision}`} repositoryId={repository.id} setting={fixRead.data} reload={reload} {...shared} />}
    </ol>
  </div>;
}

import { useQueryClient } from '@tanstack/react-query';
import FactoryStep from './FactoryStep';
import { invalidateLive } from '../../../liveCache';
import { fixSettingsKey } from './fixSettingsApi';

interface Props {
  repositoryId: string;
  /** Null while the first read is out. */
  failure: Error | null;
}

/** Step 8 before its setting was read. The other steps stay usable, because none of them needs it. */
export default function FixStepUnread({ repositoryId, failure }: Props) {
  const client = useQueryClient();
  return <FactoryStep number={8} question="Fix on a comment" term="/fix" state="missing"
    actions={failure && <button className="btn-ghost sm" type="button"
      onClick={() => { void invalidateLive(client, fixSettingsKey(repositoryId)); }}>Retry</button>}>
    {failure ? <p className="prov-error" role="alert">The /fix setting could not be read. {failure.message}</p>
      : <p className="factory-note">Loading the /fix setting…</p>}
  </FactoryStep>;
}

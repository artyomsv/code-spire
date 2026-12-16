import { useEffect, useRef } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ScrollText } from 'lucide-react';
import { groupEntries, loadReleases, type ChangelogRelease } from './whatsNew';

export const changelogReleasesKey = ['changelog', 'releases'] as const;

interface ChangelogPageProps {
  /** Called once with the newest recorded version, so opening this page counts as having seen it. */
  onSeen?: (newest: string) => void;
}

/** A ref `owner/repo#N` links to its issue on GitHub, which redirects a pull request number to the pull request. */
function refUrl(ref: string): string | null {
  const m = /^([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)#(\d+)$/.exec(ref);
  return m ? `https://github.com/${m[1]}/${m[2]}/issues/${m[3]}` : null;
}

function RefLinks({ refs }: { refs: string[] }) {
  if (refs.length === 0) return null;
  return (
    <span className="changelog-refs">
      {refs.map((ref) => {
        const url = refUrl(ref);
        return url
          ? <a key={ref} href={url} target="_blank" rel="noreferrer" className="mono">{ref}</a>
          : <span key={ref} className="mono">{ref}</span>;
      })}
    </span>
  );
}

function ReleaseCard({ release }: { release: ChangelogRelease }) {
  const groups = groupEntries([release]);
  return (
    <article className="card changelog-release" aria-labelledby={`release-${release.version}`}>
      <div className="prov-head">
        <h2 className="prov-title" id={`release-${release.version}`}>
          <span className="mono">{release.version}</span>
        </h2>
        <span className="changelog-date mono">{release.date}</span>
      </div>
      {groups.length === 0 && <p className="changelog-empty">No user-facing changes</p>}
      {groups.map((group) => (
        <section key={group.label} className="changelog-group">
          <h3>{group.label}</h3>
          <ul>
            {group.headlines.map((headline) => (
              <li key={headline}>
                {headline}{' '}
                <RefLinks refs={release.entries.find((e) => e.headline === headline)?.refs ?? []} />
              </li>
            ))}
          </ul>
        </section>
      ))}
    </article>
  );
}

/** Every recorded release, newest first, from the `releases.json` bundled into this build. */
export default function ChangelogPage({ onSeen }: ChangelogPageProps) {
  const { data: releases, isError } = useQuery({ queryKey: changelogReleasesKey, queryFn: loadReleases, staleTime: Infinity });
  const reported = useRef(false);
  const newest = releases?.[0]?.version;

  useEffect(() => {
    if (!newest || reported.current || !onSeen) return;
    reported.current = true;
    onSeen(newest);
  }, [newest, onSeen]);

  return (
    <section className="content">
      <div className="card">
        <div className="prov-head">
          <h2 className="prov-title">
            <ScrollText size={15} className="an-title-icon" /> Changelog
          </h2>
        </div>
        <p className="prov-note">What changed in each release of this dashboard and its services, newest first.</p>
        {isError && <p className="changelog-empty">The changelog could not be loaded.</p>}
        {releases && releases.length === 0 && <p className="changelog-empty">No releases recorded yet</p>}
      </div>
      {releases?.map((release) => <ReleaseCard key={release.version} release={release} />)}
    </section>
  );
}

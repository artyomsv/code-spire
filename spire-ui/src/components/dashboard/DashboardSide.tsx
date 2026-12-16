import { apiCost, seatCost } from '../../costDisplay';
import { repositoryNamer, type AuthorUse, type CredentialUse, type FileFindings } from '../../dashboardApi';
import { compactTokens, largest, share } from '../../dashboardFormat';
import CostText from '../CostText';
import Tooltip from '../Tooltip';
import SegmentBar from './SegmentBar';

/**
 * A seat call can outlive its pool member's reference (a re-armed run clears it); it is still a seat. An erased member's
 * label may since name a new member, so it is marked.
 */
function credentialName(c: CredentialUse): string {
  if (!c.label) return c.kind === 'seat' ? 'Seat (no longer named)' : 'LLM provider key';
  return c.retired ? `${c.label} (erased)` : c.label;
}

function credentialKind(c: CredentialUse): string {
  if (c.kind === 'seat') return 'seat';
  if (c.kind === 'key') return 'API key';
  return 'LLM provider';
}

/** Who paid: each seat and key by its label, with its share of calls and its cost (a seat's in blue, as its API price). */
export function PaidWith({ credentials }: { credentials: CredentialUse[] }) {
  const calls = credentials.reduce((sum, c) => sum + c.calls, 0);
  return (
    <div className="card db-side-card">
      <h2 className="db-h2">Paid with</h2>
      {credentials.length === 0 && <p className="prov-note">No calls in this period.</p>}
      {credentials.map(c => (
        <div key={`${c.ref ?? c.label ?? 'none'}-${c.kind}`} className="db-paid">
          <div className="db-paid-head">
            <span className="db-rail-name">{credentialName(c)}</span>
            <span className={c.kind === 'seat' ? 'db-tag db-tag-seat' : 'db-tag'}>{credentialKind(c)}</span>
          </div>
          <SegmentBar thin label={`${c.calls} of ${calls} calls`} length={share(c.calls, calls)}
            segments={[{ key: 'calls', value: c.calls, color: 'var(--series-1)', title: `${c.calls} calls` }]} />
          <div className="db-paid-foot mono">
            <span>{c.calls} calls · {compactTokens(c.tokens)}</span>
            <CostText cost={c.kind === 'seat' ? seatCost(c.listMillicents, c.unlisted) : apiCost(c.apiMillicents, c.unpriced)} />
          </div>
        </div>
      ))}
    </div>
  );
}

/** One author: the name cut to one line, its full text in a tooltip that focus opens as well as hover. */
function AuthorRow({ author }: { author: AuthorUse }) {
  return (
    <tr>
      <td className="db-author-cell"><span className="db-author">
        <span className="db-avatar" aria-hidden="true">{author.author.slice(0, 1).toUpperCase()}</span>
        <Tooltip label={author.author} className="db-author-tt">
          <span className="db-author-name" tabIndex={0}>{author.author}</span>
        </Tooltip>
      </span></td>
      <td className="mono">{author.pullRequests}</td>
      <td className="mono">{(author.rounds / Math.max(1, author.pullRequests)).toFixed(1)}</td>
    </tr>
  );
}

/** The people whose pull requests were reviewed, by pull requests, with how many rounds each needed on average. */
export function Authors({ authors }: { authors: AuthorUse[] }) {
  return (
    <div className="card db-side-card">
      <h2 className="db-h2">PR authors</h2>
      {authors.length === 0 ? <p className="prov-note">No reviewed pull requests in this period.</p> : (
        <table className="db-mini-table">
          <thead><tr><th scope="col">Author</th><th scope="col" className="db-fit">PRs</th>
            {/* The whole phrase names the header: a screen reader names a cell's column from it, not the tooltip. */}
            <th scope="col" className="db-fit" aria-label="Rounds per pull request">
              <Tooltip label="Rounds per pull request"><abbr tabIndex={0}>Rnd/PR</abbr></Tooltip>
            </th></tr></thead>
          <tbody>
            {authors.map(a => <AuthorRow key={a.key} author={a} />)}
          </tbody>
        </table>
      )}
      {/* The server leaves these out: GitLab events name who acted, not who opened the request (docs/UNVERIFIED.md). */}
      <p className="prov-note">GitLab merge requests, and reviews with no known forge or author id, are not ranked.</p>
    </div>
  );
}

/** The files the reviewer raised most findings on, each bar split blocker-and-major, minor, info-and-nit. */
interface TopFilesProps {
  files: FileFindings[];
  /** For the whole deployment: the same path in two repositories is two files, so each row names its repository. */
  showRepository: boolean;
}

export function TopFiles({ files, showRepository }: TopFilesProps) {
  const nameOf = repositoryNamer(files);
  const most = largest(files.map(f => f.blockerOrMajor + f.minor + f.infoOrNit), 1);
  return (
    <div className="card db-side-card db-side-last">
      <h2 className="db-h2">Files with most findings</h2>
      {files.length === 0 && <p className="prov-note">No findings in this period.</p>}
      {files.map(f => {
        const count = f.blockerOrMajor + f.minor + f.infoOrNit;
        return (
          <div key={`${f.repositoryId ?? `${f.providerType}:${f.workspace}/${f.slug}`}/${f.path}`} className="db-file">
            <div className="db-file-head"><span className="mono db-file-path" title={`${f.forgeOrigin ?? ''} ${f.workspace}/${f.slug}: ${f.path}`.trim()}>{showRepository ? `${f.workspace}/${nameOf(f)}: ${f.path}` : f.path}</span>
              <span className="mono prov-sub">{count}</span></div>
            <SegmentBar thin length={count / most}
              label={`${f.blockerOrMajor} blocker or major, ${f.minor} minor, ${f.infoOrNit} info or nit`}
              segments={[
                { key: 'high', value: f.blockerOrMajor, color: 'var(--crit)', title: `${f.blockerOrMajor} blocker or major` },
                { key: 'minor', value: f.minor, color: 'var(--warn)', title: `${f.minor} minor` },
                { key: 'low', value: f.infoOrNit, color: 'var(--muted)', title: `${f.infoOrNit} info or nit` },
              ]} />
          </div>
        );
      })}
      <p className="prov-sub db-side-foot">Red blocker and major, amber minor, grey info and nits.</p>
    </div>
  );
}

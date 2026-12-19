import { useState } from 'react';
import { useClockTick } from '../../hooks/useClockTick';
import {
  accountNames, bucketName, isPastReset, wholeNumber,
  type ForgeApiAccount, type ForgeApiBucket, type ForgeApiUsage,
} from '../../forgeApiUsageApi';
import { ForgeTopTypes, ForgeTypeTable } from './ForgeRequestTypes';

const at = (value: string): string => new Date(value).toLocaleString();
const time = (value: string): string => new Date(value).toLocaleTimeString(undefined, { timeStyle: 'short' });

/** A bucket past its reset has no used number: the bar stays empty and says "—", never 0. */
function bucketFraction(bucket: ForgeApiBucket): number | null {
  if (isPastReset(bucket) || bucket.used === null || bucket.limit <= 0) return null;
  return Math.min(1, bucket.used / bucket.limit);
}

const percentText = (fraction: number | null): string => (fraction === null ? '—' : `${Math.round(fraction * 100)} %`);

/** One bucket of one account on one line: its name, a thin bar, GitHub's numbers and the reset time. */
function BucketLine({ name, bucket }: { name: string; bucket: ForgeApiBucket }) {
  const fraction = bucketFraction(bucket);
  const resource = bucketName(bucket.resource);
  const label = `${name} · ${resource}`;
  const used = isPastReset(bucket) || bucket.used === null ? '—' : wholeNumber(bucket.used);
  return (
    <li className="db-forge-line">
      <span className="db-forge-name" title={label}><b>{name}</b> · {resource}</span>
      <span className="db-forge-bar" role="img" aria-label={`${label}: ${percentText(fraction)}`}>
        <span style={{ width: `${(fraction ?? 0) * 100}%` }} />
      </span>
      <span className="mono db-forge-num">{used} / {wholeNumber(bucket.limit)}</span>
      {isPastReset(bucket)
        ? <span className="prov-sub db-forge-num">no request since the reset</span>
        : (
          <span className="prov-sub db-forge-num" title={`resets ${at(bucket.resetAt)}, reported ${at(bucket.observedAt)}`}>
            resets {time(bucket.resetAt)}
          </span>
        )}
    </li>
  );
}

/** An account GitHub has reported no bucket for: its requests are counted, its limit is not known, so it has no bar. */
function NoBucketLine({ name, account }: { name: string; account: ForgeApiAccount }) {
  const why = account.kind === 'unidentified'
    ? 'Limits unknown: save the account again to identify it'
    : 'No limit reported yet';
  return (
    <li className="db-forge-line">
      <span className="db-forge-name" title={name}><b>{name}</b></span>
      <span className="db-forge-wide">
        <span className="mono">{wholeNumber(account.calls)} requests</span>
        <span className="prov-sub">{why}</span>
      </span>
    </li>
  );
}

interface DashboardForgeRequestsProps {
  usage: ForgeApiUsage | undefined;
  error: string;
}

/**
 * How much of GitHub's rate limit each account has used, one line each, beside the request types the deployment sent
 * most in the dashboard's period; the table by account opens on request. Every limit number is GitHub's own; an
 * account with none says so and never shows a number. Deployment-wide, whatever repository is picked.
 */
export default function DashboardForgeRequests({ usage, error }: DashboardForgeRequestsProps) {
  const [isShowingAll, setIsShowingAll] = useState(false);
  // Each minute, so a bucket whose reset time passes while the answer is on screen stops showing its old number.
  useClockTick(Boolean(usage?.accounts.some(account => account.buckets.length > 0)));
  const names = accountNames(usage?.accounts ?? []);
  if (error) return <div className="modal-msg modal-error" role="alert">{error}</div>;
  if (!usage) return <p className="prov-note" aria-busy="true">Loading GitHub requests…</p>;
  if (usage.accounts.length === 0) {
    return (
      <section aria-label="GitHub requests" className="card db-card">
        <h3 className="db-h2">GitHub requests</h3>
        <p className="prov-note">No requests yet</p>
      </section>
    );
  }
  const types = usage.requestTypes;
  return (
    <section aria-label="GitHub requests" className="card db-forge">
      <div className="db-forge-col">
        <div className="db-card-head">
          <h3 className="db-h2">GitHub rate limits</h3>
          <span className="prov-sub">Updated {at(usage.asOf)}</span>
        </div>
        <ul className="db-forge-limits" aria-label="GitHub rate limits">
          {usage.accounts.map(account => (account.buckets.length === 0
            ? <NoBucketLine key={account.source} name={names.get(account.source) ?? account.label} account={account} />
            : account.buckets.map(bucket => (
              <BucketLine key={`${account.source} ${bucket.resource}`}
                name={names.get(account.source) ?? account.label} bucket={bucket} />
            ))))}
        </ul>
      </div>
      {types.length > 0 && (
        <div className="db-forge-col">
          <div className="db-card-head">
            <h3 className="db-h2">Biggest request types</h3>
            <span className="prov-sub">all accounts, {usage.period}</span>
            <span className="db-spacer" />
            <button className="btn-ghost db-forge-all" type="button" aria-expanded={isShowingAll}
              onClick={() => setIsShowingAll(!isShowingAll)}>
              {isShowingAll ? 'Hide the table' : `Show all ${types.length}`}
            </button>
          </div>
          <ForgeTopTypes types={types} />
        </div>
      )}
      {isShowingAll && types.length > 0 && <ForgeTypeTable accounts={usage.accounts} types={types} names={names} />}
    </section>
  );
}

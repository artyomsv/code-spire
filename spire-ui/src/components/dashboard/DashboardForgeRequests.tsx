import { useState } from 'react';
import { useClockTick } from '../../hooks/useClockTick';
import {
  accountNames, bucketName, wholeNumber,
  type ForgeApiAccount, type ForgeApiBucket, type ForgeApiRequestType, type ForgeApiUsage,
} from '../../forgeApiUsageApi';
import Gauge from './Gauge';

/** The request types shown before "Show all". */
export const SHOWN_TYPES = 15;

const at = (value: string): string => new Date(value).toLocaleString();
const time = (value: string): string => new Date(value).toLocaleTimeString(undefined, { timeStyle: 'short' });

/**
 * Whether the bucket's numbers are from before its reset. The server says so at read time, and the clock says so for
 * an answer that stays on screen: the block is re-read only when a review changes, and a refused account changes none.
 */
const isPastReset = (bucket: ForgeApiBucket): boolean =>
  bucket.stale || new Date(bucket.resetAt).getTime() <= Date.now();

/** A bucket past its reset has no used number: the gauge stays empty and says "—", never 0. */
function bucketFraction(bucket: ForgeApiBucket): number | null {
  if (isPastReset(bucket) || bucket.used === null || bucket.limit <= 0) return null;
  return bucket.used / bucket.limit;
}

const percentText = (fraction: number | null): string => (fraction === null ? '—' : `${Math.round(fraction * 100)} %`);

function BucketCard({ name, bucket }: { name: string; bucket: ForgeApiBucket }) {
  const fraction = bucketFraction(bucket);
  const label = `${name} · ${bucketName(bucket.resource)}`;
  const used = isPastReset(bucket) || bucket.used === null ? '—' : wholeNumber(bucket.used);
  return (
    <div className="card db-limit">
      <Gauge fraction={fraction} value={percentText(fraction)} label={label} color="var(--series-3)" />
      <div className="db-limit-text">
        <span className="db-label" title={label}>{label}</span>
        <span className="db-limit-value">{used} / {wholeNumber(bucket.limit)}</span>
        {isPastReset(bucket)
          ? <span className="prov-sub">no request since the reset</span>
          : <span className="prov-sub" title={at(bucket.resetAt)}>resets {time(bucket.resetAt)}</span>}
        <span className="prov-sub">reported {at(bucket.observedAt)}</span>
      </div>
    </div>
  );
}

/** An account GitHub has reported no bucket for: its requests are counted, its limit is not known. */
function NoBucketCard({ name, account }: { name: string; account: ForgeApiAccount }) {
  const why = account.kind === 'unidentified'
    ? 'Limits unknown: save the account again to identify it'
    : 'No limit reported yet';
  return (
    <div className="card db-limit">
      <Gauge fraction={null} value="—" label={name} color="var(--series-3)" />
      <div className="db-limit-text">
        <span className="db-label" title={name}>{name}</span>
        <span className="db-limit-value">{wholeNumber(account.calls)} requests</span>
        <span className="prov-sub db-limit-wrap">{why}</span>
      </div>
    </div>
  );
}

interface TypeTableProps {
  accounts: ForgeApiAccount[];
  types: ForgeApiRequestType[];
  names: Map<string, string>;
}

/** One row per request type, one column per account. A type an account never sent reads 0. */
function TypeTable({ accounts, types, names }: TypeTableProps) {
  const [isShowingAll, setIsShowingAll] = useState(false);
  const shown = isShowingAll ? types : types.slice(0, SHOWN_TYPES);
  return (
    <div className="card">
      <table className="prov-table">
        <thead>
          <tr>
            <th scope="col">Request type</th>
            {accounts.map(a => <th key={a.source} scope="col" className="cell-r db-fit">{names.get(a.source)}</th>)}
            <th scope="col" className="cell-r db-fit">Limited</th>
          </tr>
        </thead>
        <tbody>
          {shown.map(t => (
            <tr key={`${t.method} ${t.pathTemplate}`}>
              <td className="mono">{t.method} {t.pathTemplate}</td>
              {accounts.map(a => (
                <td key={a.source} className="cell-r mono">{wholeNumber(t.callsBySource[a.source] ?? 0)}</td>
              ))}
              <td className={`cell-r mono${t.limitedCalls > 0 ? ' db-state-crit' : ''}`}>{wholeNumber(t.limitedCalls)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {!isShowingAll && types.length > SHOWN_TYPES && (
        <button className="btn-ghost" type="button" onClick={() => setIsShowingAll(true)}>Show all {types.length}</button>
      )}
    </div>
  );
}

interface DashboardForgeRequestsProps {
  usage: ForgeApiUsage | undefined;
  error: string;
}

/**
 * How many requests each account sent to GitHub's API in the dashboard's period, and how much of GitHub's rate limit
 * each account has left. Every limit number is GitHub's own; an account with none says so and never shows a number.
 * Deployment-wide, whatever repository is picked.
 */
export default function DashboardForgeRequests({ usage, error }: DashboardForgeRequestsProps) {
  // Each minute, so a bucket whose reset time passes while the answer is on screen stops showing its old number.
  useClockTick(Boolean(usage?.accounts.some(account => account.buckets.length > 0)));
  const names = accountNames(usage?.accounts ?? []);
  if (error) return <div className="modal-msg modal-error" role="alert">{error}</div>;
  if (!usage) return <p className="prov-note" aria-busy="true">Loading GitHub requests…</p>;
  return (
    <section aria-label="GitHub requests">
      <div className="db-head">
        <h3 className="prov-title">GitHub requests</h3>
        <span className="prov-sub">Updated {at(usage.asOf)}</span>
      </div>
      {usage.accounts.length === 0 ? (
        <p className="prov-note">No requests yet</p>
      ) : (
        <>
          <div className="db-limits">
            {usage.accounts.map(account => (account.buckets.length === 0
              ? <NoBucketCard key={account.source} name={names.get(account.source) ?? account.label} account={account} />
              : account.buckets.map(bucket => (
                <BucketCard key={`${account.source} ${bucket.resource}`}
                  name={names.get(account.source) ?? account.label} bucket={bucket} />
              ))))}
          </div>
          {usage.requestTypes.length > 0 && <TypeTable accounts={usage.accounts} types={usage.requestTypes} names={names} />}
        </>
      )}
    </section>
  );
}

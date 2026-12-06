import type { ChargeKind, ChargeLineView } from '../api';
import { formatEventTime } from '../format';
import { apiCost, INCLUDED, seatCost } from '../costDisplay';
import { formatCost } from '../money';
import CostText from './CostText';
import { TOKEN_TYPE_LABEL } from '../llmPricing';

const UNMETERED = 'unmetered';

const CALL_KIND_LABEL: Record<ChargeKind, string> = {
  REVIEW: 'Review',
  RECONCILE: 'Reconcile',
  FOLLOWUP: 'Follow-up',
  VERIFY: 'Verify',
};

/**
 * The agent a review call ran for (review agents, increment 2): a call ref is `<reviewId>|<slot>|<KIND>`, and a
 * separate agent's slot is `<commit>[#runN]@<agent>`. Only the slot segment is read, so an `@` in the review id is never
 * taken for an agent; null for the combined call and every call that is not a review.
 */
export function agentOfCallRef(callRef: string): string | null {
  const parts = callRef.split('|');
  if (parts.length < 3) return null;
  const slot = parts[parts.length - 2];
  const at = slot.lastIndexOf('@');
  return at < 0 || at === slot.length - 1 ? null : slot.slice(at + 1);
}

function callLabel(call: Call): string {
  const kind = CALL_KIND_LABEL[call.kind] ?? call.kind;
  const agent = call.kind === 'REVIEW' ? agentOfCallRef(call.callRef) : null;
  return agent ? `${kind} · ${agent}` : kind;
}

/**
 * Every charge line sharing one `callRef` is one physical LLM call, split into its token
 * dimensions. Grouping on `pricedAt` instead would be wrong even though a call's lines now share one
 * timestamp (they are written in a single transaction server-side): two calls of the same review can
 * land on the same timestamp, and only `callRef` is the call's identity.
 */
interface Call {
  callRef: string;
  kind: ChargeKind;
  model: string;
  pricedAt: string;
  lines: ChargeLineView[];
}

/** `lines` arrives ordered by `pricedAt` ascending, so a call's first-seen line already carries its
 *  earliest timestamp — used as the call's displayed time without a second pass to find the min. */
function groupByCall(lines: ChargeLineView[]): Call[] {
  const calls: Call[] = [];
  const byRef = new Map<string, Call>();
  for (const line of lines) {
    let call = byRef.get(line.callRef);
    if (!call) {
      call = { callRef: line.callRef, kind: line.kind, model: line.model, pricedAt: line.pricedAt, lines: [] };
      byRef.set(line.callRef, call);
      calls.push(call);
    }
    call.lines.push(line);
  }
  return calls;
}

/** Newest first. The wire is oldest first; ties keep the later-recorded call above the earlier one. */
function newestFirst(calls: Call[]): Call[] {
  return [...calls].reverse().sort((a, b) => Date.parse(b.pricedAt) - Date.parse(a.pricedAt));
}

/** A call is paid one way, so one seat line makes it a seat call. */
function isSeat(call: Call): boolean {
  return call.lines.some((l) => l.seat);
}

/** The API price of seat lines that have one; a seat's real cost is zero and is never mixed into this. */
function listCost(lines: ChargeLineView[]): number {
  return lines.reduce((sum, l) => sum + (l.listCostMillicents ?? 0), 0);
}

function isUnlisted(call: Call): boolean {
  return call.lines.some((l) => l.listCostMillicents == null);
}

/** The sum of what could be priced. A null line (UNKNOWN) contributes nothing to the sum without
 *  making the whole total null — a partly-priced set of lines still has a known partial figure. */
function knownCost(lines: ChargeLineView[]): number {
  return lines.reduce((sum, l) => sum + (l.costMillicents ?? 0), 0);
}

/** Every line asserts a zero: a self-hosted model, or a subscription seat that is not billed per token. */
function isUnmetered(lines: ChargeLineView[]): boolean {
  return lines.every((l) => l.pricingMode === 'UNMETERED');
}

function isUnpriced(call: Call): boolean {
  return call.lines.some((l) => l.pricingMode === 'UNKNOWN');
}

/** A call's headline cost: "unmetered" rather than "$0.00" when every line asserts a zero, and starred, or a dash, when
 *  a line in it could not be priced. Short, so it fits the sidebar beside the kind and time. */
function callCost(call: Call) {
  if (isSeat(call)) return <CostText cost={seatCost(listCost(call.lines), isUnlisted(call) ? 1 : 0)} />;
  if (isUnmetered(call.lines)) return UNMETERED;
  const cost = apiCost(knownCost(call.lines), isUnpriced(call) ? 1 : 0);
  // One call is not a total, so its amount is not graded by the totals' limits.
  return <CostText cost={{ ...cost, title: isUnpriced(call) ? cost.title : 'Call cost', tone: 'plain' }} />;
}

/**
 * A line's own money, without the rate that produced it — the server does not send one, because a rate
 * is admin-only configuration and this page is viewer-visible. `pricingMode` still separates the three
 * cases, which is what keeps a metered line that truncates to $0.0000 from reading as free.
 */
function lineDetail(line: ChargeLineView): string {
  if (line.seat) return line.listCostMillicents == null ? 'no API price' : formatCost(line.listCostMillicents);
  if (line.pricingMode === 'UNMETERED') return UNMETERED;
  if (line.pricingMode === 'UNKNOWN') return 'could not be priced';
  return formatCost(line.costMillicents);
}

/** A token line; its cost is left out when the whole call is unmetered, since the call's own line already says so. */
function lineRow(line: ChargeLineView, i: number, unmetered: boolean) {
  return (
    <div key={i} className="usage-tokens">
      {TOKEN_TYPE_LABEL[line.tokenType]}: {line.tokens.toLocaleString()} tokens
      {unmetered ? null : ` · ${lineDetail(line)}`}
    </div>
  );
}

function callRow(call: Call) {
  const seat = isSeat(call);
  const unmetered = !seat && isUnmetered(call.lines);
  return (
    <div key={call.callRef} className={`usage-call ${call.kind.toLowerCase()}`}>
      <div className="usage-call-top">
        <span className="usage-kind">{callLabel(call)}</span>
        {call.pricedAt && <span className="usage-time">{formatEventTime(call.pricedAt)}</span>}
        <span className="usage-cost">{callCost(call)}</span>
      </div>
      <div className="usage-call-meta">
        <div className="usage-model">{call.model}</div>
        {seat && <div className="usage-seat">{INCLUDED}</div>}
        {call.lines.map((line, i) => lineRow(line, i, unmetered))}
      </div>
    </div>
  );
}

interface ReviewCostCardProps {
  lines: ChargeLineView[];
  unpricedCalls: number;
}

/**
 * A review's per-call, per-token-type cost breakdown — a strict superset of the legacy single-row
 * `UsageView` it replaced (Task 2 removed the server's `usage` field entirely).
 *
 * <p>The total sums only what could be priced; when `unpricedCalls > 0` that total is explicitly
 * marked partial rather than presented as complete — a silently incomplete total is the same defect
 * the zero-vs-unknown distinction exists to remove, one layer up.
 */
export default function ReviewCostCard({ lines, unpricedCalls }: ReviewCostCardProps) {
  if (lines.length === 0) {
    return (
      <div className="card">
        <div className="head">
          <span className="k">//</span>
          <h3>Model usage</h3>
        </div>
        <div className="body">
          {/* Neutral, not the findings card's "clean" green — no calls yet is not good news on a
              review that failed before ever reaching the model. */}
          <div style={{ padding: '20px 18px', color: 'var(--text-3)', fontSize: 13 }}>
            No model calls recorded yet.
          </div>
        </div>
      </div>
    );
  }

  const calls = newestFirst(groupByCall(lines));
  const seatCalls = calls.filter(isSeat);
  // A seat call that reported nothing is unknown too, but it leaves the real Total complete.
  const unpricedApiCalls = unpricedCalls - seatCalls.filter(isUnpriced).length;

  return (
    <div className="card">
      <div className="head">
        <span className="k">//</span>
        <h3>Model usage</h3>
        <span className="badge">
          {calls.length} request{calls.length === 1 ? '' : 's'}
        </span>
      </div>
      <div className="body">
        <div className="usage-calls">
          {calls.map(callRow)}
          {seatCalls.length < calls.length && (
            <div className="usage-total">
              <span>Total</span>
              <span className="accent">
                <CostText cost={apiCost(knownCost(lines), unpricedApiCalls)} />
              </span>
            </div>
          )}
          {seatCalls.length > 0 && (
            <div className="usage-total usage-total-seat">
              <span>{INCLUDED}</span>
              <span className="accent">
                <CostText cost={seatCost(listCost(seatCalls.flatMap((c) => c.lines)), seatCalls.filter(isUnlisted).length)} />
              </span>
            </div>
          )}
          {unpricedApiCalls > 0 && (
            <div className="usage-partial">
              {unpricedApiCalls} call{unpricedApiCalls === 1 ? '' : 's'} could not be priced — this total is
              partial.
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

// Pure helpers of the round measurement (round-aware re-review, spec section 9). No I/O: collect.mjs reads the
// forge, measure.mjs and audit.mjs read the collected files. Every pattern mirrors a production literal, named beside
// it; a change to that literal needs the same change here.

export const MOLE = 'code-spire-mole';

/** ReviewWorker.renderSummary: every review body mole posts starts with this, in every state. */
const HEADER = '### Code Spire review (';

/** RoundLine.severity's sentence from the Blocker threshold (severity ladder). */
const BLOCKERS_ONLY = 'From this round only a new Blocker is posted.';

/** ReviewPostSettings: the CI notices; NativeReviewPost and PartialReviewNote: the notes of a review that never approves. */
const HOLD_MARKERS = [
  '**CI had not finished when this review started.**',
  '**The checks on this commit could not be read**',
  '**Whether CI had finished could not be confirmed for this review,**',
  '> **Partial review:**',
  '> **Not every agent finished:**',
];

const num = (re, s) => {
  const m = s.match(re);
  return m ? Number(m[1]) : null;
};

/** `owner/repo#N` as its parts; a reference in any other form is refused by name. */
export function parseRef(ref) {
  const m = String(ref).match(/^([^/]+)\/([^#]+)#(\d+)$/);
  if (!m) throw new Error(`not owner/repo#N: ${ref} (for example artyomsv/spire-test#119)`);
  return { owner: m[1], repo: m[2], n: Number(m[3]) };
}

/** The new-side line numbers a unified patch adds; null when there is no patch (a binary or too large file). */
export function addedLines(patch) {
  if (!patch) return null;
  const lines = new Set();
  let n = 0;
  for (const l of patch.split(/\r?\n/)) {
    const m = l.match(/^@@ -\d+(?:,\d+)? \+(\d+)/);
    if (m) { n = Number(m[1]); continue; }
    const first = l.charAt(0);
    if (first === '+') { lines.add(n); n++; } else if (first !== '-' && first !== '\\') n++;
  }
  return lines;
}

/** Whether a review is a round: any review whose body is a Code Spire review, dismissed and Comment included. */
export function isRound(review) {
  return typeof review?.body === 'string' && review.body.startsWith(HEADER);
}

/** The severities named in an inline comment; one comment may hold several findings. */
export function severities(text) {
  return [...String(text ?? '').matchAll(/\*\*(BLOCKER|MAJOR|MINOR|INFO|NIT)\*\*/g)].map((m) => m[1]);
}

export function isMajorOrAbove(sev) {
  return /^(BLOCKER|MAJOR)$/i.test(sev);
}

// DroppedFindingsNote.codeSpan: a fence longer than any backtick run inside, padded when the text starts or ends
// with a backtick. The capture is the text inside, which never holds the fence: without that rule a span could run
// on from a handle ("by `alice`; `src/B.java:3`") into the next entry.
const SPAN = '(`+) ?((?:(?!\\1).)+?) ?\\1';

function pathLine(text) {
  const cut = text.lastIndexOf(':');
  if (cut < 0) return { path: text, line: null };
  const line = Number(text.slice(cut + 1));
  return Number.isInteger(line) ? { path: text.slice(0, cut), line } : { path: text, line: null };
}

/** DeclinedSection.how. */
function howOf(text) {
  if (text.startsWith('withdrawn after a reply')) return 'reply';
  if (text.startsWith('thread resolved')) return 'resolved';
  if (text.startsWith('declined in the thread')) return 'reconcile';
  return 'declined';
}

/** DeclinedSection.lines: "**Declined (N):** `path:line` (Major), withdrawn after a reply by `handle`; …, and M more." */
function declinedOf(body) {
  const m = body.match(/^\*\*Declined \((\d+)\):\*\* (.*)$/m);
  if (!m) return null;
  const entries = [];
  const re = new RegExp(`${SPAN} \\((\\w+)\\), (withdrawn after a reply|thread resolved|declined in the thread|declined)`, 'g');
  for (const e of m[2].matchAll(re)) {
    entries.push({ ...pathLine(e[2]), severity: e[3].toUpperCase(), how: howOf(e[4]) });
  }
  return { total: Number(m[1]), entries };
}

/** What one review body says, each field null when its line is absent (a body from before the slices, or round 1). */
export function reviewFacts(body) {
  const b = String(body ?? '');
  // ReviewPostSettings.roundLine and limitLine, at a line start: the summary after it is model text.
  const round = b.match(/^\*\*Round (\d+)(, round limit)?\.\*\*/m);
  // RoundLine's Major sentence; before the severity ladder it did not say "are posted".
  const level = b.match(/From round (\d+) only findings at Major and above (?:(?:are posted and )?block this pull request(?:; (\d+) open findings? below Major (?:does|do) not)?|are posted)\./);
  // NativeReviewPost.withVerdictLine: an approval adds its second sentence since the severity ladder.
  const verdict = b.match(/^\*\*Verdict:\*\* (approve|changes requested)(?:\. No further push is needed\.)?$/m);
  const reconciled = b.match(/\*\*Reconciliation:\*\* (\d+) closed · (\d+) still open/);
  return {
    round: round ? Number(round[1]) : null,
    atLimit: round ? Boolean(round[2]) : null,
    levelFrom: level ? Number(level[1]) : null,
    openBelowMajor: level ? Number(level[2] ?? 0) : null,
    blockersOnly: round ? b.includes(BLOCKERS_ONLY) : null,
    deltaFrom: (b.match(/Reviewed the changes since `([0-9a-f]{7,40})`/) || [])[1] ?? null,
    verdict: verdict ? verdict[1] : null,
    // NewFindingScope.countNote (severity ladder): one note for every reason, with no list.
    notPostedByLadder: num(/> \*\*Note:\*\* (\d+) new findings? (?:was|were) not posted\. (?:It does|They do) not block/, b),
    // NewFindingScope before the ladder, both variants; RoundLimitScope.withNote starts the same and is told apart by its reason.
    notPostedOffDelta: num(/> \*\*Note:\*\* (\d+) new findings? (?:below Major )?(?:was|were) not posted: (?!this pull request reached the round limit|from the round limit)/, b),
    notPostedAtLimit: num(/> \*\*Note:\*\* (\d+) new findings? (?:was|were) not posted: (?:this pull request reached the round limit|from the round limit)/, b),
    // DeclinedSection.matched.
    matchedDeclined: num(/> \*\*Note:\*\* (\d+) findings? matched a declined finding/, b),
    // NewFindingScope.unbounded.
    notCompared: /could not be compared, so new findings were not limited to lines changed/.test(b) || null,
    declined: declinedOf(b),
    findings: num(/\*\*Findings:\*\* (\d+)/, b),
    reconciledClosed: reconciled ? Number(reconciled[1]) : null,
    reconciledOpen: reconciled ? Number(reconciled[2]) : null,
    holdMarker: HOLD_MARKERS.some((m) => b.includes(m)) || null,
  };
}

/** The round's mode, from its lines: only Blockers, the old limit, a raised level, a delta only, or the whole change. */
export function modeOf(facts) {
  if (facts.blockersOnly) return 'blockers';
  if (facts.atLimit) return 'limit';
  if (facts.levelFrom != null) return 'raised';
  if (facts.deltaFrom != null) return 'delta';
  return 'full';
}

const unescape = (s) => s.replace(/&lt;/g, '<');

/**
 * The findings a body lists as not posted (DroppedFindingsNote.listOf and DeclinedSection.matched), each with the
 * note it sits under, and per note the count the note gives against the count listed: a long summary gets the count
 * alone (NewFindingScope.keepOnly), and a list past its cap ends "and N more".
 */
export function listedItems(body) {
  const items = [];
  const notes = {};
  let source = null;
  for (const line of String(body ?? '').split(/\r?\n/)) {
    const note = line.match(/^> \*\*Note:\*\* (\d+) (?:new )?findings? /);
    if (note) {
      source = /reached the round limit|from the round limit/.test(line) ? 'atLimit'
        : /matched a declined finding/.test(line) ? 'declinedMatch'
          : /not posted\. (?:It does|They do) not block/.test(line) ? 'ladder'
            : /not posted/.test(line) ? 'offDelta' : null;
      if (source) notes[source] = { said: Number(note[1]), listed: 0 };
      continue;
    }
    if (!source) continue;
    const more = line.match(/^> - and (\d+) more$/);
    if (more) {
      notes[source].more = Number(more[1]);
      continue;
    }
    const item = line.match(new RegExp(`^> - ${SPAN} \\((\\w+)\\): (.*)$`));
    if (item) {
      items.push({ ...pathLine(item[2]), severity: item[3].toUpperCase(), message: unescape(item[4]), source });
      notes[source].listed++;
      continue;
    }
    if (!line.startsWith('>')) source = null;
  }
  for (const n of Object.values(notes)) n.unlisted = Math.max(0, n.said - n.listed);
  return { items, notes };
}

/** The 1-based round of each thread: the review its root comment belongs to, else the first round at or after it. */
export function assignRounds(rounds, threads) {
  const byId = new Map(rounds.map((r, i) => [r.id, i + 1]));
  const times = rounds.map((r) => Date.parse(r.at));
  return threads.map((t) => {
    if (t.reviewId != null && byId.has(t.reviewId)) return byId.get(t.reviewId);
    const at = Date.parse(t.at);
    const i = times.findIndex((r) => r >= at - 120000);
    return i < 0 ? rounds.length || null : i + 1;
  });
}

/** Each round's outcome (plan ruling 2). */
export function outcomes(rounds) {
  const native = rounds.some((r) => [r.state, r.dismissedAs].some((s) => s === 'APPROVED' || s === 'CHANGES_REQUESTED'));
  return rounds.map((r) => {
    // A dismissed review keeps its first state in the timeline's review_dismissed event (collect.mjs reads it): a
    // push dismisses a stale approval when the branch rule says so (artyomsv/code-spire#537, three approvals).
    const state = r.state === 'DISMISSED' && r.dismissedAs ? r.dismissedAs : r.state;
    if (state === 'APPROVED') return 'approve';
    if (state === 'CHANGES_REQUESTED') return 'changes';
    const f = reviewFacts(r.body);
    if (f.verdict === 'changes requested') return 'changes';
    if (f.verdict === 'approve') {
      if (native || f.holdMarker) return 'hold';
      if (f.atLimit) {
        const held = listedItems(r.body).items.some((i) => i.source === 'atLimit' && isMajorOrAbove(i.severity));
        return held ? 'hold' : 'ambiguous';
      }
      return 'approve';
    }
    return r.state === 'DISMISSED' ? 'unknown' : 'degraded';
  });
}

export function median(values) {
  if (!values.length) return null;
  const s = [...values].sort((a, b) => a - b);
  const mid = Math.floor(s.length / 2);
  return s.length % 2 ? s[mid] : (s[mid - 1] + s[mid]) / 2;
}

const STILL_OPEN = '**Still open after'; // ReviewWorker.renderVerdictReply

function isMoleStillOpen(reply) {
  return reply.by === MOLE && String(reply.text).startsWith(STILL_OPEN);
}

/** One pull request's section 9 numbers. `n` is the default "block from round" when no body names it. */
export function measurePr(pr, { n = 3 } = {}) {
  const rounds = [...pr.rounds].filter(isRound).sort((a, b) => a.at.localeCompare(b.at));
  const facts = rounds.map((r) => reviewFacts(r.body));
  const outs = outcomes(rounds);
  const threadRounds = assignRounds(rounds, pr.threads);
  const from = facts.find((f) => f.levelFrom != null)?.levelFrom ?? n;

  const firstApprove = outs.indexOf('approve');
  const last = outs.length - 1;
  let openBelow = null;
  if (last >= 0 && outs[last] === 'approve') {
    if (facts[last].openBelowMajor != null) {
      openBelow = { findings: facts[last].openBelowMajor, source: 'body' };
    } else {
      const at = Date.parse(rounds[last].at);
      const open = pr.threads.filter((t) => !t.resolved && Date.parse(t.at) <= at
        && !t.severities.some(isMajorOrAbove)).length;
      openBelow = { findings: open, source: 'threads' };
    }
  }

  // The rounds from N on, and the new threads they opened.
  let blocking = 0;
  let nonBlocking = 0;
  pr.threads.forEach((t, i) => {
    if (threadRounds[i] == null || threadRounds[i] < from) return;
    if (t.severities.some(isMajorOrAbove)) blocking++; else nonBlocking++;
  });

  // Withdrawn by a reply, then "Still open" again in the same thread.
  const withdrawnAt = new Map();
  facts.forEach((f, i) => (f.declined?.entries ?? []).filter((e) => e.how === 'reply').forEach((e) => {
    const key = `${e.path}:${e.line}`;
    if (!withdrawnAt.has(key)) withdrawnAt.set(key, Date.parse(rounds[i].at));
  }));
  let stillOpenAfterWithdrawal = 0;
  for (const t of pr.threads) {
    const at = withdrawnAt.get(`${t.path}:${t.originalLine}`) ?? withdrawnAt.get(`${t.path}:${t.line}`);
    if (at == null) continue;
    if (t.replies.some((r) => isMoleStillOpen(r) && Date.parse(r.at) >= at)) stillOpenAfterWithdrawal++;
  }

  const notPosted = { ladder: 0, offDelta: 0, atLimit: 0, declinedMatch: 0, unlisted: 0 };
  for (const r of rounds) {
    for (const [source, note] of Object.entries(listedItems(r.body).notes)) {
      notPosted[source] += note.said;
      notPosted.unlisted += note.unlisted;
    }
  }

  const modes = {};
  facts.forEach((f) => { const m = modeOf(f); modes[m] = (modes[m] || 0) + 1; });

  return {
    ref: pr.ref,
    rounds: rounds.length,
    from,
    roundsToApproval: firstApprove < 0 ? null : firstApprove + 1,
    outcomes: outs,
    reachedNine: rounds.length >= 9,
    limitHeld: outs.some((o, i) => o === 'hold' && facts[i].atLimit),
    ambiguous: outs.filter((o) => o === 'ambiguous').length,
    roundsFromN: Math.max(0, rounds.length - from + 1),
    blocking,
    nonBlocking,
    openBelow,
    stillOpenAfterWithdrawal,
    threadsWithTwoStillOpen: pr.threads.filter((t) => t.replies.filter(isMoleStillOpen).length >= 2).length,
    roundMismatch: facts.filter((f, i) => f.round != null && f.round !== i + 1).length,
    notPosted,
    notCompared: facts.filter((f) => f.notCompared).length,
    modes,
  };
}

/** Section 9's table over many pull requests. */
export function measure(prs, opts = {}) {
  const per = prs.map((p) => measurePr(p, opts));
  const approved = per.filter((p) => p.roundsToApproval != null);
  const nine = per.filter((p) => p.reachedNine);
  const fromN = per.reduce((a, p) => a + p.roundsFromN, 0);
  const sum = (f) => per.reduce((a, p) => a + f(p), 0);
  const withOpen = per.filter((p) => p.openBelow && p.openBelow.findings > 0);
  const count = (o) => sum((p) => p.outcomes.filter((x) => x === o).length);
  return {
    per,
    total: {
      prs: per.length,
      medianRoundsToApproval: median(approved.map((p) => p.roundsToApproval)),
      approved: approved.length,
      neverApproved: per.length - approved.length,
      reachedNine: nine.length,
      reachedNineLimitHeld: nine.filter((p) => p.limitHeld).length,
      blockingPerRoundFromN: fromN ? sum((p) => p.blocking) / fromN : null,
      nonBlockingPerRoundFromN: fromN ? sum((p) => p.nonBlocking) / fromN : null,
      roundsFromN: fromN,
      approvedWithOpenBelowMajor: { prs: withOpen.length, findings: withOpen.reduce((a, p) => a + p.openBelow.findings, 0) },
      stillOpenAfterWithdrawal: { threads: sum((p) => p.stillOpenAfterWithdrawal), prs: per.filter((p) => p.stillOpenAfterWithdrawal > 0).length },
      threadsWithTwoStillOpen: { threads: sum((p) => p.threadsWithTwoStillOpen), prs: per.filter((p) => p.threadsWithTwoStillOpen > 0).length },
      degraded: count('degraded'),
      unknown: count('unknown'),
      ambiguous: count('ambiguous'),
      roundMismatch: sum((p) => p.roundMismatch),
      notCompared: sum((p) => p.notCompared),
      notPosted: ['ladder', 'offDelta', 'atLimit', 'declinedMatch', 'unlisted']
        .reduce((o, k) => ({ ...o, [k]: sum((p) => p.notPosted[k]) }), {}),
    },
  };
}

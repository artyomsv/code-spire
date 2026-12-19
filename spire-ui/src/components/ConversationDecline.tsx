import type { ReviewEvent } from '../api';

/**
 * The endings that are not messages: the bot stayed quiet (`FollowUpDeclined`, PR #457), the reply was refused
 * (`FollowUpRefused`: a closed pull request, a cap, a harness that would not run) or its run failed
 * (`FollowUpFailed`). Nothing was posted for them, so they are kept out of the turns that count and pair the thread's
 * messages; each only ends one pending reply and says why.
 */
const UNANSWERED_TYPES = new Set(['FollowUpDeclined', 'FollowUpRefused', 'FollowUpFailed']);

/** The stored events of a reply thread's back-and-forth, in order: a person's reply, the bot's answer, the above. */
const CONVERSATION_TYPES = new Set(['AuthorReplied', 'FollowUpGenerated', ...UNANSWERED_TYPES]);

/** Every conversation event stored under `threadRef`, endings with no message included, in the order they happened. */
export function threadEventsOf(events: ReviewEvent[], threadRef: string): ReviewEvent[] {
  return events.filter((e) => e.threadRef === threadRef && CONVERSATION_TYPES.has(e.type));
}

/**
 * The thread's messages only: what counts a thread's replies and pairs them with the forge's transcript. Declines,
 * refusals and failures are left out.
 */
export function withoutDeclines(threadEvents: ReviewEvent[]): ReviewEvent[] {
  return threadEvents.filter((e) => !UNANSWERED_TYPES.has(e.type));
}

/**
 * What a thread holds after its opening message. Found by the opener itself: a refusal may be stored before the
 * thread's first message, so the opener is not always the first event.
 */
export function eventsAfterOpener(threadEvents: ReviewEvent[], opening: ReviewEvent): ReviewEvent[] {
  return threadEvents.slice(threadEvents.indexOf(opening) + 1);
}

/** The last conversation event of a thread, or undefined when there is none. */
export function lastConversationEvent(threadEvents: ReviewEvent[]): ReviewEvent | undefined {
  const conversation = threadEvents.filter((e) => CONVERSATION_TYPES.has(e.type));
  return conversation[conversation.length - 1];
}

/** The replies a thread still waits on: by comment id, plus a count of those stored without one (before V122). */
interface PendingReplies {
  waiting: Set<string>;
  ended: Set<string>;
  unnamed: number;
}

function askReply(pending: PendingReplies, reply: ReviewEvent): void {
  if (!reply.commentId) pending.unnamed += 1;
  // A redelivered reply that already ended (answered, declined, or refused or failed on the result lane) is not
  // waiting again.
  else if (!pending.ended.has(reply.commentId)) pending.waiting.add(reply.commentId);
}

/**
 * A refusal or a failure stored on the result lane without a comment id (before 2026-12-19) ends one waiting reply of
 * its thread, the oldest: an id-less reply first (those are older), else the first reply by order.
 */
function endOldestReply(pending: PendingReplies): void {
  if (pending.unnamed > 0) {
    pending.unnamed -= 1;
    return;
  }
  const oldest = pending.waiting.values().next();
  if (!oldest.done) pending.waiting.delete(oldest.value);
}

function endReply(pending: PendingReplies, ending: ReviewEvent): void {
  const refusedOrFailed = ending.type === 'FollowUpRefused' || ending.type === 'FollowUpFailed';
  // Refused before any answer was started (a cap, a harness that would not prepare): the delivery it was written for
  // stored no reply, so it ends none, with or without an id. A stored reply with the same id came from another
  // delivery of the comment, which was sent on and gets its own ending.
  if (refusedOrFailed && ending.lane === 'integration') return;
  if (refusedOrFailed && !ending.commentId) {
    endOldestReply(pending);
    return;
  }
  // A refusal or a failure on the result lane counts as ended too: when the comment is delivered again after a run
  // that failed, the server starts no second run and writes no second ending, so waiting again would never end.
  if (ending.commentId) {
    pending.ended.add(ending.commentId);
    pending.waiting.delete(ending.commentId);
  }
  // Replies stored without an id fall back to the order rule whichever reply this ending names: a reply stored before
  // V122 and redelivered after it is stored again with its id, and its named ending must end the id-less copy too
  // (code-quality/M-6). An answer ends every earlier one; a decline, a refusal or a failure one of them.
  if (ending.type === 'FollowUpGenerated') pending.unnamed = 0;
  else pending.unnamed = Math.max(0, pending.unnamed - 1);
}

/**
 * Whether a person's reply still waits for the bot. Each reply carries its comment id, and so do the answer, the
 * decline, the refusal and the failure that end it (V122): a reply waits until an ending with its own id, so a late
 * decline of an older reply never ends a newer one (code-quality/M-1). Replies stored without an id fall back to their
 * order: any later ending counts. A refusal or a failure stored on the result lane without an id ends the oldest
 * waiting reply. One on the integration lane ends none, with or without an id: its reply was never stored.
 */
export function hasPendingReply(threadEvents: ReviewEvent[]): boolean {
  const pending: PendingReplies = { waiting: new Set(), ended: new Set(), unnamed: 0 };
  for (const e of threadEvents) {
    if (e.type === 'AuthorReplied') askReply(pending, e);
    else if (e.type === 'FollowUpGenerated' || UNANSWERED_TYPES.has(e.type)) endReply(pending, e);
  }
  return pending.waiting.size > 0 || pending.unnamed > 0;
}

/** The server's detail reads "reply not answered: <why>" or "harness reply refused: <why>"; the note keeps the why. */
function reasonOf(unanswered: ReviewEvent): string {
  return unanswered.det.replace(/^(reply not answered|harness reply refused):\s*/i, '');
}

interface DeclinedNoteProps {
  threadEvents: ReviewEvent[];
}

/**
 * A quiet note under a thread whose latest reply got no answer (declined, refused or failed), so the reader sees why
 * instead of a "responding…" mark that never ends. While another reply still waits, or after a later one, the thread
 * is pending and the note goes.
 */
export function DeclinedNote({ threadEvents }: DeclinedNoteProps) {
  const last = lastConversationEvent(threadEvents);
  if (!last || !UNANSWERED_TYPES.has(last.type) || hasPendingReply(threadEvents)) return null;
  return <div className="convo-note">Not answered: {reasonOf(last)}</div>;
}

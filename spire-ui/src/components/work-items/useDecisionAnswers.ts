import { useEffect, useRef, type RefObject } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import * as approvalsApi from './approvalsApi';
import { useDecisionForm, type Answering, type FormOptions } from './useDecisionForm';
import { refreshWorkItem } from './useWorkItemChanges';
import { workKeys } from './workQueries';

export type { Answering } from './useDecisionForm';

/** One answer to send: what it is, the gate it binds, and the request that carries its key. */
export interface Send {
  kind: Exclude<Answering, null>;
  /** The gate and version the answer is for, plus the kind when two answers share an approve value. */
  bind: string;
  approve: boolean;
  run: (key: string) => Promise<void>;
  done: string;
}

interface Attempt { key: string; gate: string; approve: boolean; note: string }

/** Reuse an answer identity after a transport failure, but never attach it to a different gate, answer or note. */
function attemptFor(previous: Attempt | null, { bind, approve }: Send, note: string): Attempt {
  if (previous && previous.gate === bind && previous.approve === approve && previous.note === note) return previous;
  return { key: crypto.randomUUID(), gate: bind, approve, note };
}

/** A conflict means that the item and its decisions changed. */
async function rereadAfterConflict(client: QueryClient, itemId: string) {
  void client.invalidateQueries({ queryKey: workKeys.lists() });
  void client.invalidateQueries({ queryKey: workKeys.steps(itemId) });
  void client.invalidateQueries({ queryKey: workKeys.drafts(itemId) });
  await Promise.all([
    client.invalidateQueries({ queryKey: workKeys.allApprovals() }),
    client.invalidateQueries({ queryKey: workKeys.item(itemId), exact: true }),
  ]);
}

interface Options extends FormOptions {
  onDecided: (notice: string) => void;
}

/** Sends the answers of one decision: the answer identity, what a refusal says, and the re-read after either. */
export function useDecisionAnswers(itemId: string, { gateKey, isOpen, onDecided }: Options) {
  const client = useQueryClient();
  const state = useDecisionForm({ gateKey, isOpen });
  const { setAnswering, setAnswerError, openCurrent, settle, close: _close, ...form } = state;
  const attempt = useRef<Attempt | null>(null);
  const live = useRef(true);
  useEffect(() => { live.current = true; return () => { live.current = false; }; }, []);

  async function send(request: Send) {
    const current = attemptFor(attempt.current, request, form.note);
    attempt.current = current; setAnswering(request.kind); setAnswerError('');
    try {
      await request.run(current.key);
      refreshWorkItem(client, itemId);
      if (live.current) { settle(); onDecided(request.done); }
    } catch (failure) { await refused(failure, { client, itemId, state, live, attempt }); }
    finally { if (live.current) setAnswering(null); }
  }

  return { ...form, send, reviewReplacement() { attempt.current = null; openCurrent(); } };
}

interface ConflictContext {
  client: QueryClient;
  itemId: string;
  state: ReturnType<typeof useDecisionForm>;
  live: RefObject<boolean>;
  attempt: RefObject<Attempt | null>;
}

async function refused(failure: unknown, { client, itemId, state, live, attempt }: ConflictContext) {
  if (live.current) state.setAnswerError(failure instanceof Error ? failure.message : String(failure));
  if (!(failure instanceof approvalsApi.DecisionConflict)) return;
  attempt.current = null;
  if (live.current) {
    state.setNote('');
    if (failure.superseded) state.close();
  }
  await rereadAfterConflict(client, itemId);
}

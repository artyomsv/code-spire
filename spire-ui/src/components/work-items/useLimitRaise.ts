import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { LimitRaiseRefused, limitRaiseKey, raiseLimits, readLimitRaise, type LimitRaiseInput, type LimitRaisePreview } from './raiseLimitsApi';
import { raiseDecision, type RaiseDecision } from './raiseLimitsNumbers';
import { successText } from './raiseLimitsText';

export interface RaiseLimitsProps {
  item: WorkItemDetail;
  /** Starting an action; the page clears what an earlier action said and numbers this one. */
  started: () => number;
  /** The item changed. `started` is the number this action was given. */
  changed: (notice: string | undefined, started: number) => void;
}

export interface RaisePanelProps extends RaiseLimitsProps { onClose: () => void }

/** The form's values and setters, once the current limits were read. */
export interface RaiseForm {
  preview: LimitRaisePreview;
  decision: RaiseDecision;
  note: string;
  setAdoptChoice: (adopt: boolean) => void;
  setTypedBuilds: (builds: string) => void;
  setNote: (note: string) => void;
}

/** What is on screen is old; the panel reads it again. After `limit_build_ended` that read is refused with the same reason. */
const STALE = new Set(['limits_changed', 'work_item_changed', 'limit_build_ended']);

const isStale = (failure: unknown) => failure instanceof LimitRaiseRefused && STALE.has(failure.reason);

function failureText(failure: unknown): string {
  if (isStale(failure)) return 'The numbers changed. Check them again.';
  return failure instanceof Error ? failure.message : String(failure);
}

/** Sends one raise at a time. Once the panel is gone, an answer touches neither it nor the page. */
function useRaiseRequest({ item, started, changed, onClose }: RaisePanelProps, reread: () => Promise<unknown>) {
  const [busy, setBusy] = useState(false), [error, setError] = useState('');
  const active = useRef(true), sending = useRef(false);
  useEffect(() => { active.current = true; return () => { active.current = false; }; }, []);

  async function send(phase: string, input: LimitRaiseInput) {
    if (sending.current) return;
    sending.current = true;
    const number = started(); setBusy(true); setError('');
    try {
      await raiseLimits(item, input);
      if (active.current) { changed(successText(phase), number); onClose(); }
    } catch (failure) {
      if (isStale(failure)) await reread();
      if (active.current) setError(failureText(failure));
    } finally {
      sending.current = false;
      if (active.current) setBusy(false);
    }
  }
  return { busy, error, send };
}

/** The panel's state: the read of the current limits, what the admin chose, what that would do, and the request. */
export function useLimitRaise(props: RaisePanelProps) {
  const { id } = props.item;
  const query = useQuery({ queryKey: limitRaiseKey(id), queryFn: () => readLimitRaise(id), staleTime: 0 });
  // A cached answer of an earlier visit is not what the admin confirms: only a read made since the panel opened counts.
  const preview = query.isFetchedAfterMount && query.isSuccess ? query.data : undefined;
  const [adoptChoice, setAdoptChoice] = useState<boolean | null>(null), [typedBuilds, setTypedBuilds] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const { busy, error, send } = useRaiseRequest(props, () => query.refetch());
  const decision = preview && raiseDecision(preview, { adoptChoice, typedBuilds });
  const isReady = decision !== undefined && !query.isFetching && decision.hasValidBuilds && (decision.isAdopted || decision.builds > 0)
    && decision.blocked.length === 0 && note.trim() !== '';

  async function submit() {
    if (!isReady || !preview || !decision) return;
    await send(preview.phase, { expectedRevision: preview.revision, adoptLimits: decision.isAdopted,
      extraRuns: preview.repairs ? 0 : decision.builds, extraRepairs: preview.repairs ? decision.builds : 0, note: note.trim(), newLimits: decision.after });
  }

  const form: RaiseForm | undefined = preview && decision ? { preview, decision, note, setAdoptChoice, setTypedBuilds, setNote } : undefined;
  return { query, preview, form, busy, error, isReady, submit };
}

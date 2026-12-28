import { useMutation, useQuery } from '@tanstack/react-query';
import { useLayoutEffect, useRef, useState } from 'react';
import { resumePreview, resumeSuspended, type ResumeChoice, type ResumePreview } from './resumeApi';
import { workKeys } from './workQueries';

export interface ResumeTarget {
  id: string;
  revision: number;
  started: () => number;
  done: (number: number) => void;
}

/** The two calls of the dialog: the preview that a person reads, and the command that acts on it. */
export function useResumeCalls({ id, revision, started, done }: ResumeTarget) {
  const query = useQuery({
    queryKey: workKeys.resume(id, revision), queryFn: () => resumePreview(id),
    retry: false, gcTime: 0, refetchOnMount: 'always', refetchOnWindowFocus: false, refetchOnReconnect: false,
  });
  const submit = useMutation({
    mutationFn: async (request: Parameters<typeof resumeSuspended>[1]) => {
      const number = started();
      await resumeSuspended(id, request);
      return number;
    },
    onSuccess: done,
    retry: false,
  });
  const preview = query.data;
  const stale = preview !== undefined && preview.revision !== revision;
  const error = submit.error ?? query.error;
  return { query, submit, preview, stale, error, busy: submit.isPending || submit.isSuccess,
    ready: preview !== undefined && !stale && !query.isFetching && !error };
}

type Calls = ReturnType<typeof useResumeCalls>;

/** What the person selected. A new item, revision or preview clears it, because it was selected on other evidence. */
export function useResumeSelection({ id, revision }: ResumeTarget, binding: string | undefined) {
  const [choice, setChoice] = useState<ResumeChoice | null>(null);
  const [confirmation, confirm] = useState<ResumePreview | null>(null);
  const [changed, setChanged] = useState(false);
  function dismiss() {
    confirm(null);
    setChoice(null);
  }
  useLayoutEffect(dismiss, [id, revision, binding]);
  return { choice, confirmation, changed, setChanged, confirm, dismiss,
    select: (value: ResumeChoice) => { setChanged(false); setChoice(value); } };
}

type Selection = ReturnType<typeof useResumeSelection>;

/** Reads the preview once more and restarts only when it is still the one that the person confirmed. */
export function useConfirmedRestart({ id, revision }: ResumeTarget, { query, submit, busy }: Calls, selection: Selection) {
  const active = useRef<symbol | null>(null);
  useLayoutEffect(() => {
    active.current = Symbol();
    return () => { active.current = null; };
  }, [id, revision]);
  return async (choice: ResumeChoice, note: string) => {
    const { confirmation } = selection;
    if (!confirmation || busy) return;
    const current = active.current;
    const { data, error } = await query.refetch();
    if (!current || current !== active.current) return;
    const confirmed = !error && data?.binding === confirmation.binding && data.revision === revision
      && data.choices.some(o => o.choice === choice && o.available);
    if (confirmed) {
      submit.mutate({ expectedRevision: revision, binding: confirmation.binding, choice, note });
      return;
    }
    selection.setChanged(true);
    selection.dismiss();
  };
}

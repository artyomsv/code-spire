import * as approvalsApi from './approvalsApi';
import type { Send } from './useDecisionAnswers';

/** What the two answer buttons say, and what is reported after each: a verify result gate asks about a result, not permission. */
export interface AnswerWords {
  yes: string;
  yesBusy: string;
  no: string;
  noBusy: string;
  approved: (phase: string) => string;
  rejected: (phase: string) => string;
}
export const RESULT_WORDS: AnswerWords = {
  yes: 'Retry build', yesBusy: 'Retrying…', no: 'Stop', noBusy: 'Stopping…',
  approved: () => 'Retrying the build.', rejected: () => 'Stopped after verification.',
};
export const PERMISSION_WORDS: AnswerWords = {
  yes: 'Approve', yesBusy: 'Approving…', no: 'Reject', noBusy: 'Rejecting…',
  approved: phase => `Approved the ${phase} decision. The item continues.`,
  rejected: phase => `Rejected the ${phase} decision. The item stops here.`,
};

interface Source {
  gate: approvalsApi.Gate | null;
  note: string;
  words: AnswerWords;
  draftName: string;
  send: (request: Send) => Promise<void>;
}

/** The answers to one gate, each bound to the gate and version on screen. With no gate they send nothing. */
export function decisionRequests({ gate, note, words, draftName, send }: Source) {
  const bind = gate ? `${gate.id}:${gate.version}` : '';
  return {
    refreshLand() {
      if (gate?.phase === 'land') void send({ kind: true, bind: `${bind}:refresh-land`, approve: false,
        done: 'Requested a new land decision.', run: key => approvalsApi.refreshLand(gate, key, note) });
    },
    approve() {
      if (gate) void send({ kind: true, bind, approve: true, done: words.approved(gate.phase), run: key => approvalsApi.answer(gate, key, true, note) });
    },
    reject() {
      if (gate) void send({ kind: false, bind, approve: false, done: words.rejected(gate.phase), run: key => approvalsApi.answer(gate, key, false, note) });
    },
    // Revise is a rejection that keeps the item going (decision 8): the note is what the next run is given.
    revise() {
      if (gate) void send({ kind: 'revise', bind: `${bind}:revise`, approve: false,
        done: `Asked for a new ${draftName}. The factory writes it with your note.`, run: key => approvalsApi.revise(gate, key, note) });
    },
    // Accept unverified goes on with the build that waits (artyomsv/code-spire#615). The note is required: it is the only
    // record of why a build was delivered without its checks.
    acceptUnverified() {
      if (gate) void send({ kind: 'accept', bind: `${bind}:accept`, approve: true,
        done: 'Accepted the build unverified. The item continues.', run: key => approvalsApi.acceptUnverified(gate, key, note.trim()) });
    },
  };
}

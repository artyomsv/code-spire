import type { PostedVerdict } from './api';

/** How the dashboard names a posted verdict. */
export const POSTED_LABEL: Record<PostedVerdict, string> = { approved: 'Approved', changes_requested: 'Changes requested', commented: 'Comment' };

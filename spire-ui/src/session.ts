/** The dashboard's own session, as `/api/me` reports it. */
export interface Me {
  authEnabled: boolean;
  authenticated: boolean;
  user: string;
  roles: string[];
  /**
   * The caller's own OIDC subject, shown in the session menu as the operator id. Optional so an
   * older backend that does not send it still parses.
   */
  subject?: string;
  /**
   * The deployed version, shown in the rail. With authentication on, empty unless the caller is a
   * viewer or an admin; with it off, sent to everyone. Optional for an older backend.
   */
  version?: string;
  /**
   * The newest release this operator has seen in the changelog, or empty when none is recorded. Null
   * when the server could not read it, and absent from an older backend: both show the "What's new"
   * dialog nothing and record nothing, because empty would be taken for a fresh operator.
   */
  changelogSeenVersion?: string | null;
}

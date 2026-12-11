/** The dashboard's own session, as `/api/me` reports it. */
export interface Me {
  authEnabled: boolean;
  authenticated: boolean;
  user: string;
  roles: string[];
  /**
   * The caller's own OIDC subject. Needed because operator_identity is keyed on it and
   * nothing else lists operators, so without this an admin would be asked to type a value
   * nobody can see. Optional so an older backend that does not send it still parses.
   */
  subject?: string;
  /**
   * The deployed version, shown in the rail. With authentication on, empty unless the caller is a
   * viewer or an admin; with it off, sent to everyone. Optional for an older backend.
   */
  version?: string;
}

import type { ReactElement } from 'react';
import { useLocation } from 'react-router';
import { Brain, Container, FileText, KeyRound, SlidersHorizontal, UsersRound } from 'lucide-react';

interface SettingsScreen {
  /** In single quotes: SettingsLinksNameRealScreensTest (spire-orchestrator) reads the screens of this file. */
  path: string;
  name: string;
  icon: ReactElement;
}

const GENERAL_ICON = (
  <svg className="ic" viewBox="0 0 16 16" fill="none">
    <path d="M2 4h9M2 8h12M2 12h6" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
    <circle cx="13" cy="4" r="1.6" stroke="currentColor" strokeWidth="1.4" />
    <circle cx="9" cy="12" r="1.6" stroke="currentColor" strokeWidth="1.4" />
  </svg>
);

const CONTEXT_ICON = (
  <svg className="ic" viewBox="0 0 16 16" fill="none">
    <ellipse cx="8" cy="3.6" rx="5" ry="2.1" stroke="currentColor" strokeWidth="1.4" />
    <path d="M3 3.6v8.8c0 1.16 2.24 2.1 5 2.1s5-.94 5-2.1V3.6" stroke="currentColor" strokeWidth="1.4" />
    <path d="M3 8c0 1.16 2.24 2.1 5 2.1s5-.94 5-2.1" stroke="currentColor" strokeWidth="1.4" />
  </svg>
);

const REPOSITORIES_ICON = (
  <svg className="ic" viewBox="0 0 16 16" fill="none">
    <circle cx="4" cy="3.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
    <circle cx="4" cy="12.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
    <circle cx="12" cy="3.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
    <path d="M4 5.4v5.2" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
    <path d="M12 5.4c0 3.4-3.5 3.6-6 5.1" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
  </svg>
);

const DEAD_LETTER_ICON = (
  <svg
    className="ic"
    viewBox="0 0 16 16"
    fill="none"
    stroke="currentColor"
    strokeWidth="1.4"
    strokeLinecap="round"
    strokeLinejoin="round"
  >
    <rect x="2" y="2" width="12" height="12" rx="2.5" />
    <path d="M8 5.4v3.4" />
    <circle cx="8" cy="11" r="0.8" fill="currentColor" stroke="none" />
  </svg>
);

const SCREENS: ReadonlyArray<SettingsScreen> = [
  { path: '/settings/memory', name: 'Memory', icon: <Brain className="ic" size={16} /> },
  { path: '/settings/accounts', name: 'Accounts', icon: <UsersRound className="ic" size={16} /> },
  { path: '/settings/general', name: 'General', icon: GENERAL_ICON },
  // Work sources left the rail: where tickets come from, and who may start work, are part of a repository's Factory tab
  // now. Profiles stay here because every repository shares them.
  { path: '/settings/profiles', name: 'Profiles', icon: <SlidersHorizontal className="ic" size={16} aria-hidden="true" /> },
  { path: '/settings/context', name: 'Context', icon: CONTEXT_ICON },
  { path: '/settings/repositories', name: 'Repositories', icon: REPOSITORIES_ICON },
  { path: '/settings/ai-providers', name: 'AI providers', icon: <KeyRound className="ic" size={16} /> },
  { path: '/settings/image-registries', name: 'Image registries', icon: <Container className="ic" size={16} /> },
  { path: '/settings/prompts', name: 'Prompts', icon: <FileText className="ic" /> },
  // A dead-letter row carries the raw payload of the message that failed: a wire record quoting source or carrying a
  // brokered credential. So it is admin-only for a second reason: not merely configuration, but disclosure.
  { path: '/settings/dlq', name: 'Dead-letter', icon: DEAD_LETTER_ICON },
];

/** The Configure section of the rail. The caller shows it to an administrator only. */
export default function SettingsNav() {
  const { pathname } = useLocation();
  return (
    <>
      <div className="label">Configure</div>
      {SCREENS.map(({ path, name, icon }) => (
        <a key={path} className={pathname.startsWith(path) ? 'active' : ''} href={`#${path}`}>
          {icon}
          {name}
        </a>
      ))}
    </>
  );
}

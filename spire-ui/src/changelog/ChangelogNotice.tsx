import { Link } from 'react-router';
import { ScrollText } from 'lucide-react';
import Tooltip from '../components/Tooltip';
import { markChangelogSeen } from '../api';
import type { Me } from '../session';
import ChangelogPage from './ChangelogPage';
import WhatsNewDialog from './WhatsNewDialog';

interface ChangelogProps {
  me: Me | null;
}

/**
 * The top bar's changelog link, and the "What's new" dialog that opens once after an upgrade. Every
 * operator may read what changed; the dialog is the notice, so the link carries no unread dot.
 */
export default function ChangelogNotice({ me }: ChangelogProps) {
  return (
    <>
      <Tooltip label="Changelog">
        <Link className="iconbtn" to="/changelog" aria-label="Changelog">
          <ScrollText size={17} />
        </Link>
      </Tooltip>
      <WhatsNewDialog me={me} />
    </>
  );
}

/** The changelog page; opening it signed in records the newest release as seen. */
export function ChangelogRoute({ me }: ChangelogProps) {
  return <ChangelogPage onSeen={me?.authenticated ? markChangelogSeen : undefined} />;
}

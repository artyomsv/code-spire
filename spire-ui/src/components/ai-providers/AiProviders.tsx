import { useSearchParams } from 'react-router';
import HarnessesTab from './HarnessesTab';
import ModelsTab from './ModelsTab';
import ProvidersTab from './ProvidersTab';
import { useAddressChanges } from './useAddressChanges';

const TABS = [
  { id: 'keys', label: 'Providers and keys' },
  { id: 'models', label: 'Models' },
  { id: 'harnesses', label: 'Harnesses' },
] as const;

type TabId = (typeof TABS)[number]['id'];

function TabBar({ tab, onSelect }: { tab: TabId; onSelect: (id: TabId) => void }) {
  return (
    <div className="panel-tabs ai-tabs" role="tablist" aria-label="AI providers">
      {TABS.map(entry => (
        <button key={entry.id} type="button" role="tab" id={`ai-tab-${entry.id}`} aria-selected={entry.id === tab}
          aria-controls="ai-tab-panel" className={entry.id === tab ? 'panel-tab on' : 'panel-tab'}
          onClick={() => onSelect(entry.id)}>
          {entry.label}
        </button>
      ))}
    </div>
  );
}

/** Settings → AI providers. The tab is in the address (`?tab=`), so a link and a reload open the same one. */
export default function AiProviders() {
  const [params, setParams] = useSearchParams();
  // Held here, not in the tab: opening another tab must not lose which keys still need a check.
  const addressChanges = useAddressChanges();
  const wanted = params.get('tab');
  const tab: TabId = TABS.find(entry => entry.id === wanted)?.id ?? 'keys';

  function select(id: TabId) {
    const next = new URLSearchParams(params);
    next.set('tab', id);
    setParams(next, { replace: true });
  }

  return (
    <section className="content">
      <TabBar tab={tab} onSelect={select} />
      <div role="tabpanel" id="ai-tab-panel" aria-labelledby={`ai-tab-${tab}`}>
        {tab === 'keys' && <ProvidersTab addressChanges={addressChanges} />}
        {tab === 'models' && <ModelsTab />}
        {tab === 'harnesses' && <HarnessesTab />}
      </div>
    </section>
  );
}

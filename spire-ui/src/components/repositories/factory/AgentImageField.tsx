import SettingField from '../../SettingField';

interface Props {
  /** The names this deployment lists for the harness. */
  names: string[];
  value: string;
  onChange: (name: string) => void;
}

/** Whether the choice is on screen: something is listed, or something is saved that has to be seen to be changed. */
export const offersAgentImage = (names: string[], value: string) => names.length > 0 || value !== '';

/**
 * The agent image a build and its checks run in, by the name the operator listed. Never a free image reference: the
 * image runs beside the factory's credentials, so only the deployment may name one.
 */
export default function AgentImageField({ names, value, onChange }: Props) {
  return <SettingField label="Agent image" scope="build setup" hint="What the agent of a build can run, and each check that has no tools of its own. Choose one with your toolchain to compile and test. The names come from the deployment.">
    <select aria-label="Agent image" value={value} onChange={event => onChange(event.target.value)}>
      <option value="">{"the harness's own, with no toolchain"}</option>
      {names.map(name => <option key={name} value={name}>{name}</option>)}
      {value && !names.includes(value) && <option value={value}>{value} (not configured here)</option>}
    </select></SettingField>;
}

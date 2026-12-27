interface MeterProps {
  label: string;
  value: number;
  max: number;
  /** The same in words, for assistive technology; the row shows it beside the bar too. */
  text: string;
}

/** A thin bar for a use against a limit. The numbers stand beside it, so the colour is never the only sign. */
export default function Meter({ label, value, max, text }: MeterProps) {
  const shown = Math.min(value, max);
  return (
    <div className={value >= max ? 'key-meter full' : 'key-meter'} role="meter" aria-label={label}
      aria-valuemin={0} aria-valuemax={max} aria-valuenow={shown} aria-valuetext={text}>
      <span style={{ width: `${(shown / max) * 100}%` }} />
    </div>
  );
}

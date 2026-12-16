/**
 * A half-circle gauge for a value against a limit. `fraction` null means the use could not be read or the limit is
 * not set: the arc stays empty and the value says why, so an unknown is never drawn as zero.
 */
interface GaugeProps {
  fraction: number | null;
  value: string;
  label: string;
  /** A CSS colour; a gauge past 90 % turns to the warning colour whatever it is. */
  color: string;
}

export const ARC = 'M12 62 A48 48 0 0 1 108 62';

export function arcColor(fraction: number | null, color: string): string {
  if (fraction !== null && fraction >= 1) return 'var(--crit)';
  if (fraction !== null && fraction >= 0.9) return 'var(--warn)';
  return color;
}

export default function Gauge({ fraction, value, label, color }: GaugeProps) {
  const filled = fraction === null ? 0 : Math.min(100, Math.max(0, fraction * 100));
  return (
    <svg className="db-gauge" viewBox="0 0 120 70" role="img" aria-label={`${label}: ${value}`}>
      <path d={ARC} pathLength={100} className="db-track" />
      {filled > 0 && (
        <path d={ARC} pathLength={100} className="db-arc" stroke={arcColor(fraction, color)}
          strokeDasharray={`${filled} 100`} />
      )}
      <text x="60" y="58" textAnchor="middle" className="db-gauge-value">{value}</text>
    </svg>
  );
}

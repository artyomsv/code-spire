import Tooltip from './Tooltip';

function toggleTheme() {
  const root = document.documentElement;
  const cur =
    root.getAttribute('data-theme') ||
    (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  root.setAttribute('data-theme', cur === 'dark' ? 'light' : 'dark');
}

/** The top bar's light/dark switch. */
export default function ThemeToggle() {
  return (
    <Tooltip label="Toggle theme">
      <button className="iconbtn" id="themeBtn" aria-label="Toggle theme" onClick={toggleTheme}>
        <svg width="16" height="16" viewBox="0 0 16 16" fill="none">
          <path
            d="M13 9.5A5.5 5.5 0 0 1 6.5 3a5.5 5.5 0 1 0 6.5 6.5Z"
            stroke="currentColor"
            strokeWidth="1.3"
            fill="none"
          />
        </svg>
      </button>
    </Tooltip>
  );
}

import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Me } from '../session';
import { RailFoot } from './RailFoot';

const SESSION = { authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] };

describe('RailFoot', () => {
  it('shows the deployed version beside Connected', () => {
    const { container } = render(<RailFoot me={{ ...SESSION, version: '0.0.0-TEST' }} />);
    expect(container.textContent).toBe('Connected · v0.0.0-TEST');
    expect(screen.getByText('v0.0.0-TEST')).toHaveClass('mono');
  });

  it('shows Connected alone when the server sends no version', () => {
    const { container } = render(<RailFoot me={{ ...SESSION, version: '' }} />);
    expect(container.textContent).toBe('Connected');
  });

  it('shows Connected alone for an older server without the field', () => {
    const { container } = render(<RailFoot me={SESSION} />);
    expect(container.textContent).toBe('Connected');
  });

  it('shows Connected alone when the version is not a string', () => {
    const me = { ...SESSION, version: { TEST: 1 } } as unknown as Me;
    const { container } = render(<RailFoot me={me} />);
    expect(container.textContent).toBe('Connected');
  });

  it('does not claim a connection the session probe never got', () => {
    const { container } = render(<RailFoot me={null} />);
    expect(container.textContent).toBe('Session check failed at load. Reload the page.');
  });
});

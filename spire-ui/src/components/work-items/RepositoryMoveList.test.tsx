import { fireEvent, render, screen, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import RepositoryMoveList, { targetsOf } from './RepositoryMoveList';
import type { ProfileUser } from './profileVersions';

const user = (index: number, overrides: Partial<ProfileUser> = {}): ProfileUser => ({ repositoryId: `TEST-${index}`, repository: `TEST-owner/TEST-${index}`,
  revision: index, uses: [{ version: 3, ceiling: true, labels: ['TEST-label'] }], ...overrides });
const lines = () => within(screen.getByRole('list', { name: 'Repositories that will change' })).getAllByRole('listitem');

it('writes one line per repository: name, places and the version change', () => {
  render(<RepositoryMoveList version={4} users={[user(1)]} />);
  expect(screen.getByText('1 repository will change')).toBeInTheDocument();
  expect(lines()).toHaveLength(1);
  expect(lines()[0]).toHaveTextContent('TEST-owner/TEST-1ceiling · TEST-labelv3 → v4');
  expect(screen.getByText(/Open approvals in these repositories must be answered again/)).toBeInTheDocument();
});
it('puts two older versions of one repository on one line', () => {
  render(<RepositoryMoveList version={4} users={[user(1, { uses: [
    { version: 2, ceiling: true, labels: [] }, { version: 3, ceiling: false, labels: ['TEST-label'] }] })]} />);
  expect(lines()).toHaveLength(1);
  expect(within(lines()[0]).getByText('v2, v3 → v4')).toBeInTheDocument();
  expect(within(lines()[0]).getByText('ceiling · TEST-label')).toBeInTheDocument();
});
it('names only the places that change', () => {
  render(<RepositoryMoveList version={3} users={[user(1, { uses: [
    { version: 2, ceiling: true, labels: [] }, { version: 3, ceiling: false, labels: ['TEST-label'] }] })]} />);
  expect(within(lines()[0]).getByText('v2 → v3')).toBeInTheDocument();
  expect(within(lines()[0]).getByText('ceiling')).toBeInTheDocument();
});
it('shows five repositories as they are, and folds a sixth behind Show all', () => {
  const view = render(<RepositoryMoveList version={4} users={[1, 2, 3, 4, 5].map(index => user(index))} />);
  expect(lines()).toHaveLength(5);
  expect(screen.queryByRole('button')).toBeNull();
  view.rerender(<RepositoryMoveList version={4} users={[1, 2, 3, 4, 5, 6].map(index => user(index))} />);
  expect(screen.getByText('6 repositories will change')).toBeInTheDocument();
  expect(lines()).toHaveLength(5);
  const button = screen.getByRole('button', { name: 'Show all 6' });
  expect(button).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(button);
  expect(lines()).toHaveLength(6);
  expect(screen.getByRole('button', { name: 'Show the first 5' })).toHaveAttribute('aria-expanded', 'true');
});
it('targets every repository with the revision that was read', () => {
  expect(targetsOf([user(4), user(9)])).toEqual([{ repositoryId: 'TEST-4', revision: 4 }, { repositoryId: 'TEST-9', revision: 9 }]);
});

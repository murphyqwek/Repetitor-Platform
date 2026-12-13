import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { api, type Profile } from '../api';
import { Account } from './Account';

const navigation = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => navigation }));

const parent: Profile = { id: 'parent', login: 'demo-parent', firstName: 'Ольга', surname: 'Демо', patronymic: null,
  roles: ['PARENT'], nameRequested: true, blocked: false };
const student: Profile = { ...parent, id: 'child', roles: ['STUDENT'], login: 'student', firstName: 'Илья', grade: 9 };

it('lets a parent open a student profile and request the existing login details', async () => {
  vi.spyOn(api, 'session').mockResolvedValue(parent);
  const fetch = vi.fn(async (path: string) => {
    if (path === '/api/v1/students/my') return Response.json([student]);
    if (path === '/api/v1/students/child') return Response.json(student);
    if (path === '/api/v1/students/child/credentials') return Response.json({ login: 'example-student', password: 'example-password' });
    if (path === '/api/v1/student-requests/my?page=0') return Response.json({ content: [], first: true, last: true, totalPages: 0 });
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  render(<Account />);
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Открыть профиль' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(await dialog.findByText('Класс: 9')).toBeVisible();
  await user.click(dialog.getByRole('button', { name: 'Показать данные для входа' }));
  expect(await dialog.findByText('example-student')).toBeVisible();
  await user.click(dialog.getByRole('button', { name: 'Скрыть данные для входа' }));
  expect(dialog.queryByText('example-password')).not.toBeInTheDocument();
});

import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { api, type Profile } from '../api';
import { Account } from './Account';
import { Invitations } from './Staff';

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

it('submits a student request with consent and the required idempotency key', async () => {
  vi.spyOn(api, 'session').mockResolvedValue(parent);
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/students/my') return Response.json([]);
    if (path === '/api/v1/student-requests/my?page=0') return Response.json({ content: [], first: true, last: true, totalPages: 0 });
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === '/api/v1/student-requests' && options?.method === 'POST') return Response.json({}, { status: 201 });
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  render(<Account />);
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Подать заявку' }));
  const dialog = within(screen.getByRole('dialog'));
  await user.type(dialog.getByLabelText('Имя'), 'Илья');
  await user.type(dialog.getByLabelText('Фамилия'), 'Демо');
  await user.type(dialog.getByLabelText('Класс'), '9');
  await user.click(dialog.getByRole('checkbox', { name: 'Согласен на обработку данных ученика' }));
  await user.click(dialog.getByRole('button', { name: 'Отправить заявку' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const submission = fetch.mock.calls.find(([path]) => path === '/api/v1/student-requests')?.[1];
  expect(submission?.headers).toMatchObject({ 'Idempotency-Key': expect.any(String), 'X-XSRF-TOKEN': 'test-csrf' });
  expect(JSON.parse(String(submission?.body))).toMatchObject({ firstName: 'Илья', surname: 'Демо', grade: 9, policyVersion: expect.any(String) });
});

it('shows the plain invitation code returned by Identity', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  vi.stubGlobal('fetch', vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === '/api/v1/invitations/parents' && options?.method === 'POST') {
      expect(options.headers).toMatchObject({ 'Idempotency-Key': expect.any(String) });
      return new Response('DEMO-INVITE', { headers: { 'Content-Type': 'text/plain' } });
    }
    return Response.json({ content: [], first: true, last: true, totalPages: 0 });
  }));
  render(<Invitations kind="parents" />);
  await userEvent.click(screen.getByRole('button', { name: 'Создать приглашение' }));
  expect(await screen.findByLabelText('Код приглашения')).toHaveValue('DEMO-INVITE');
});

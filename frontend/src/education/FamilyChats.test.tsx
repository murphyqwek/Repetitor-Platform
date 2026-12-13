import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { FamilyChats } from './FamilyChats';
import { Library } from './Materials';

const teacher: Profile = { id: 't', login: 'teacher', roles: ['TEACHER'], surname: 'Петров', firstName: 'Иван',
  patronymic: null, blocked: false, nameRequested: true };
const chat = { id: 'chat', studentName: 'Орлов Илья', studentId: 's', teacherName: 'Петров Иван', teacherId: 't',
  parentName: 'Орлова Анна', parentId: 'p' };
const root = '/education-api/data/family-chats';

afterEach(() => vi.unstubAllGlobals());

it('opens a three-person chat using the linked parent and sends a message', async () => {
  document.cookie = 'XSRF-TOKEN=csrf; path=/';
  const fetch = vi.fn(async (path: string, init: RequestInit) => {
    if (path.startsWith('/api/v1/directory/users?type=STUDENT&fio=')) {
      return Response.json({ content: [{ id: 's', surname: 'Орлов', firstName: 'Илья', grade: 9,
        parents: [{ id: 'p', surname: 'Орлова', firstName: 'Анна' }] }] });
    }
    if (path === root && init.method === 'POST') return Response.json(chat);
    if (path === root + '/chat/messages' && init.method === 'POST') return new Response(null, { status: 204 });
    return Response.json([]);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<FamilyChats user={teacher} />);
  await user.click(screen.getByRole('button', { name: 'Создать чат' }));
  await user.type(screen.getByLabelText('ФИО ученика'), 'Орлов');
  await user.click(await screen.findByRole('button', { name: /втроём.*Орлова Анна/ }));
  const message = await screen.findByLabelText('Сообщение');
  await user.type(message, 'Добрый день!{Enter}');
  await waitFor(() => expect(message).toHaveValue(''));
  const posted = fetch.mock.calls.filter(([, init]) => init.method === 'POST');
  expect(posted.map(([path, init]) => [path, JSON.parse(String(init.body))])).toEqual([
    [root, { studentId: 's', parentId: 'p' }],
    [root + '/chat/messages', { clientId: expect.any(String), text: 'Добрый день!' }],
  ]);
});

it('offers the administrator libraries by name and closes the menu on an outside click', async () => {
  vi.stubGlobal('fetch', async (path: string) => {
    if (path.startsWith('/api/v1/directory/users?type=TEACHER')) return Response.json({ content: [teacher] });
    if (path === '/education-api/data/materials?parentId=root&teacherId=t') {
      return Response.json({ folders: [{ id: 'folder', name: 'Уроки' }], files: [] });
    }
    throw new Error(path);
  });
  const user = userEvent.setup();
  render(<Library user={{ ...teacher, roles: ['ADMIN'], id: 'admin' }} />);
  await user.selectOptions(screen.getByRole('combobox'), await screen.findByRole('option', { name: 'Петров Иван' }));
  const menu = await screen.findByLabelText('Действия с Уроки');
  await user.click(menu);
  expect(menu.closest('details')).toHaveAttribute('open');
  await user.click(document.body);
  expect(menu.closest('details')).not.toHaveAttribute('open');
});

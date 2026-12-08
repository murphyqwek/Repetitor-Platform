import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { Chat } from './Chat';
import * as client from './client';

const course: client.Course = { id: 'course', title: 'Математика', teacherId: 'teacher', meetingUrl: null, chatMode: 'NORMAL' };
const student: Profile = { id: 'student', login: 'demo-student', firstName: 'Илья', surname: 'Демо', patronymic: null,
  roles: ['STUDENT'], nameRequested: true, blocked: false };

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it('adds a line with Shift+Enter and submits once with Enter', async () => {
  vi.stubGlobal('EventSource', class { close() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const request = vi.spyOn(client, 'request').mockImplementation(async (_, method) => method === 'POST'
    ? { messageId: 'sent' } : { messages: [], nextCursor: null, hasMore: false, canSendMessages: true });
  const user = userEvent.setup();
  render(<Chat course={course} user={student} manage={false} />);
  const message = await screen.findByRole('textbox', { name: 'Сообщение' });

  await user.type(message, 'Первая строка{Shift>}{Enter}{/Shift}Вторая строка');
  expect(message).toHaveValue('Первая строка\nВторая строка');
  expect(request.mock.calls.some(([, method]) => method === 'POST')).toBe(false);
  fireEvent.keyDown(message, { key: 'Enter', isComposing: true });
  expect(request.mock.calls.some(([, method]) => method === 'POST')).toBe(false);

  await user.keyboard('{Enter}');
  await waitFor(() => expect(message).toHaveValue(''));
  expect(request.mock.calls.filter(([, method]) => method === 'POST')).toEqual([
    ['/education-api/chat/course', 'POST', { clientMessageId: expect.any(String), text: 'Первая строка\nВторая строка', attachmentIds: [], mode: 'NORMAL' }],
  ]);
});

it('keeps chat history visible while removing the composer for a restricted student', async () => {
  let canSendMessages = false;
  let source: { onopen?: () => void } | undefined;
  vi.stubGlobal('EventSource', class {
    onopen?: () => void;
    constructor() { source = this; }
    close() {}
  });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  vi.spyOn(client, 'request').mockImplementation(async () => ({
    messages: [{ id: 'existing', text: 'Прочитайте условие', announcement: false, createdAt: '2026-12-01T10:00:00Z',
      attachments: [], author: { id: 'teacher', displayName: 'Преподаватель', role: 'TEACHER' } }],
    nextCursor: null, hasMore: false, canSendMessages,
  }));
  render(<Chat course={course} user={student} manage={false} />);

  const notice = 'Вам ограничили возможность писать в этом чате';
  expect(await screen.findByText(notice)).toBeVisible();
  expect(screen.getByText('Прочитайте условие')).toBeVisible();
  expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Прикрепить файл' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Отправить сообщение' })).not.toBeInTheDocument();

  canSendMessages = true;
  act(() => source?.onopen?.());
  expect(await screen.findByRole('textbox', { name: 'Сообщение' })).toBeVisible();
  canSendMessages = false;
  act(() => source?.onopen?.());
  expect(await screen.findByText(notice)).toBeVisible();
  expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
});

it('switches feeds independently for each viewer and reloads general chat when returning', async () => {
  vi.stubGlobal('EventSource', class { close() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const teacher: Profile = { ...student, id: 'teacher', login: 'teacher', roles: ['TEACHER'] };
  const message = (id: string, text: string, announcement: boolean): client.ChatMessage => ({
    id, text, announcement, createdAt: '2026-12-01T10:00:00Z', attachments: [],
    author: { id: teacher.id, displayName: 'Преподаватель', role: 'TEACHER' },
  });
  const history = [message('general', 'Первое сообщение', false), message('announcement', 'Урок перенесён', true)];
  const request = vi.spyOn(client, 'request').mockImplementation(async (path, method, value) => {
    if (method === 'POST') {
      const command = value as { text: string; mode: 'NORMAL' | 'ANNOUNCEMENTS' };
      history.push(message('new', command.text, command.mode === 'ANNOUNCEMENTS'));
      return { messageId: 'new' };
    }
    return { messages: history.filter(item => item.announcement === path.includes('mode=ANNOUNCEMENTS')),
      nextCursor: null, hasMore: false, canSendMessages: true };
  });
  render(<>
    <section aria-label="Преподаватель"><Chat course={course} user={teacher} manage /></section>
    <section aria-label="Ученик"><Chat course={course} user={student} manage={false} /></section>
  </>);
  const teacherChat = within(screen.getByRole('region', { name: 'Преподаватель' }));
  const studentChat = within(screen.getByRole('region', { name: 'Ученик' }));
  const user = userEvent.setup();

  await teacherChat.findByText('Первое сообщение');
  await user.selectOptions(teacherChat.getByRole('combobox', { name: 'Режим чата' }), 'ANNOUNCEMENTS');
  expect(await teacherChat.findByText('Урок перенесён')).toBeVisible();
  expect(teacherChat.queryByText('Первое сообщение')).not.toBeInTheDocument();
  expect(teacherChat.getByRole('textbox', { name: 'Объявление' })).toBeVisible();
  expect(studentChat.getByRole('combobox', { name: 'Режим чата' })).toHaveValue('NORMAL');

  await user.type(studentChat.getByRole('textbox', { name: 'Сообщение' }), 'Новое сообщение{Enter}');
  expect(await studentChat.findByText('Новое сообщение')).toBeVisible();
  await user.selectOptions(teacherChat.getByRole('combobox', { name: 'Режим чата' }), 'NORMAL');
  expect(await teacherChat.findByText('Новое сообщение')).toBeVisible();
  expect(teacherChat.queryByText('Урок перенесён')).not.toBeInTheDocument();

  await user.selectOptions(studentChat.getByRole('combobox', { name: 'Режим чата' }), 'ANNOUNCEMENTS');
  expect(await studentChat.findByText('Урок перенесён')).toBeVisible();
  expect(studentChat.queryByRole('textbox')).not.toBeInTheDocument();
  expect(request.mock.calls.some(([, method]) => method === 'PATCH')).toBe(false);
});

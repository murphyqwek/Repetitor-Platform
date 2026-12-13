import { act, render, screen } from '@testing-library/react';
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

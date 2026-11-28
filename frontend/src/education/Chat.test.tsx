import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { Chat } from './Chat';
import * as client from './client';

const course: client.Course = { id: 'course', title: 'Математика', teacherId: 'teacher', meetingUrl: null, chatMode: 'NORMAL' };
const student: Profile = { id: 'student', login: 'demo-student', firstName: 'Илья', surname: 'Демо', patronymic: null,
  roles: ['STUDENT'], nameRequested: true, blocked: false };

it('adds a line with Shift+Enter and submits once with Enter', async () => {
  vi.stubGlobal('EventSource', class { close() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const request = vi.spyOn(client, 'request').mockImplementation(async (_, method) => method === 'POST'
    ? { messageId: 'sent' } : { messages: [], nextCursor: null, hasMore: false });
  const user = userEvent.setup();
  render(<Chat course={course} user={student} manage={false} />);
  const message = screen.getByRole('textbox', { name: 'Сообщение' });

  await user.type(message, 'Первая строка{Shift>}{Enter}{/Shift}Вторая строка');
  expect(message).toHaveValue('Первая строка\nВторая строка');
  expect(request.mock.calls.some(([, method]) => method === 'POST')).toBe(false);
  fireEvent.keyDown(message, { key: 'Enter', isComposing: true });
  expect(request.mock.calls.some(([, method]) => method === 'POST')).toBe(false);

  await user.keyboard('{Enter}');
  await waitFor(() => expect(message).toHaveValue(''));
  expect(request.mock.calls.filter(([, method]) => method === 'POST')).toEqual([
    ['/education-api/chat/course', 'POST', { clientMessageId: expect.any(String), text: 'Первая строка\nВторая строка', attachmentIds: [] }],
  ]);
});

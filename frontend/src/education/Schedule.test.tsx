import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { Schedule } from './Schedule';

it('localizes a short lesson and accepts the corrected Moscow time range', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path.startsWith('/education-api/data/courses/course/schedule?')) return Response.json({ lessons: [] });
    if (path === '/education-api/data/courses/course/lesson-series') {
      return Response.json({ items: [], nextCursor: null, hasMore: false });
    }
    if (path === '/education-api/data/courses/course/lessons' && options?.method === 'POST') {
      expect(JSON.parse(String(options.body))).toEqual({
        startsAt: '2026-12-11T11:34+03:00', endsAt: '2026-12-11T13:00+03:00',
      });
      return Response.json({}, { status: 201 });
    }
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Schedule courseId="course" manage />);
  await user.click(screen.getByRole('button', { name: 'Добавить занятие' }));
  const start = screen.getByLabelText('Начало, МСК');
  const end = screen.getByLabelText('Окончание, МСК');
  fireEvent.change(start, { target: { value: '2026-12-11T11:34' } });
  fireEvent.change(end, { target: { value: '2026-12-11T11:38' } });
  await user.click(screen.getByRole('button', { name: 'Сохранить' }));
  expect(screen.getByRole('alert')).toHaveTextContent('Занятие должно длиться от 5 до 300 минут.');
  expect(fetch.mock.calls.some(([, options]) => options?.method === 'POST')).toBe(false);
  fireEvent.change(end, { target: { value: '2026-12-11T13:00' } });
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: 'Сохранить' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

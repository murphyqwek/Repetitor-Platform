import { render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { Schedule } from './Schedule';

it('shows other teachers and administrators the schedule without lesson controls', async () => {
  vi.stubGlobal('fetch', async (path: string) => Response.json(path.endsWith('/lesson-series') ? {
    items: [{ id: 'series', weekdays: [1], startTime: '15:00:00', durationMinutes: 45, startDate: '2026-09-01' }],
  } : { lessons: [{ kind: 'SINGLE', startsAt: new Date().toISOString(), endsAt: new Date().toISOString() }] }));
  render(<Schedule courseId="course" showSeries canJoin={false} />);
  expect(await screen.findByText('Разовое занятие')).toBeVisible();
  expect(await screen.findByText(/45 мин/)).toBeVisible();
  expect(screen.queryByRole('link', { name: 'Открыть онлайн-занятие' })).not.toBeInTheDocument();
  for (const name of ['Перенести', 'Отменить', 'Добавить занятие', 'Добавить серию', 'Остановить']) {
    expect(screen.queryByRole('button', { name })).not.toBeInTheDocument();
  }
});

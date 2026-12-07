import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { Assignments } from './Assignments';
import { TaskText } from './TaskEditor';

const root = '/assignment-api/data';
const teacher: Profile = { id: 'teacher', login: 'teacher', firstName: 'Анна', surname: 'Демо', patronymic: null,
  roles: ['TEACHER'], nameRequested: true, blocked: false };
const subject = { id: 1, name: 'Математика' };
const task = { id: 'task', subjectId: 1, versionId: 'v1', version: 1, statement: 'Сколько будет 2 + 2?',
  answerType: 'NUMBER', maxScore: 1, origin: 'PRIVATE', teacherId: 'teacher', topics: [], examPositions: [],
  images: [], answerConfig: {}, correctAnswer: { acceptedAnswers: ['4'] } };
const page = (items: unknown[]) => ({ items, nextCursor: null, hasMore: false });

it('renders task Markdown with scoped image links and ignores external images', () => {
  const image = { id: 'fe5004c9-22db-4a56-ab6b-741bfae25a68', fileName: 'plot.png', downloadUrl: '/api/v1/tasks/task/versions/v1/images/file/content' };
  render(<TaskText text={`**График**\n\n![Рисунок][plot]\n\n[plot]: attachment:${image.id}\n\n![Внешнее](https://other.invalid/image.png)`} images={[image]} />);
  expect(screen.getByText('График').tagName).toBe('STRONG');
  expect(screen.getByRole('img', { name: 'Рисунок' })).toHaveAttribute('src', root + '/tasks/task/versions/v1/images/file/content');
  expect(screen.queryByRole('img', { name: 'Внешнее' })).not.toBeInTheDocument();
});

it('lets a teacher save a task with the typed answer payload', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([]));
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === root + '/tasks' && options?.method === 'POST') {
      return Response.json({ id: task.id, versionId: 'v1', version: 1, publicationState: 'ACTIVE' }, { status: 201 });
    }
    if (path === root + '/tasks/task') return Response.json(task);
    if (path === root + '/tasks/task/versions/v1/publication') return Response.json({ publicationState: 'ACTIVE' });
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Assignments user={teacher} />);
  await user.click(await screen.findByRole('button', { name: 'Новая задача' }));
  const dialog = within(screen.getByRole('dialog'));
  await user.type(dialog.getByLabelText('Условие', { exact: true }), task.statement);
  await user.selectOptions(dialog.getByLabelText('Тип ответа'), 'NUMBER');
  await user.type(dialog.getByLabelText('Допустимые ответы, по одному на строку'), '4');
  await user.click(dialog.getByRole('button', { name: 'Сохранить задачу' }));
  expect(await screen.findByText(task.statement)).toBeVisible();
  const post = fetch.mock.calls.find(([path]) => path === root + '/tasks')?.[1];
  expect(JSON.parse(String(post?.body))).toMatchObject({ statement: task.statement, subjectId: 1, answerType: 'NUMBER',
    answerConfig: {}, correctAnswer: { acceptedAnswers: ['4'] }, maxScore: 1 });
});

it('shows students the task without editing or history controls', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  vi.stubGlobal('fetch', vi.fn(async (path: string, options?: RequestInit) => {
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([{ ...task, origin: 'IMPORTED' }]));
    if (path === root + '/tasks/task') return Response.json({ ...task, origin: 'IMPORTED', explanation: 'Черновик решения' });
    if (path === root + '/tasks/task/solve') {
      expect(JSON.parse(String(options?.body))).toEqual({ versionId: 'v1', answer: { value: '4' } });
      return Response.json({ score: 1, maximum: 1 });
    }
    throw new Error(`Unexpected request ${path}`);
  }));
  render(<Assignments user={{ ...teacher, roles: ['STUDENT'] }} />);
  await userEvent.click(await screen.findByRole('button', { name: 'Открыть' }));
  await waitFor(() => expect(screen.getByText('Задача · версия 1')).toBeVisible());
  expect(screen.queryByRole('button', { name: 'Редактировать' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'История версий' })).not.toBeInTheDocument();
  expect(screen.queryByText('Правильный ответ')).not.toBeInTheDocument();
  expect(screen.queryByText('Черновик решения')).not.toBeInTheDocument();
  await userEvent.type(screen.getByLabelText('Ответ'), '4');
  await userEvent.click(screen.getByRole('button', { name: 'Сдать ответ' }));
  expect(await screen.findByText('Верно. Баллы 1 из 1.')).toBeVisible();
});

it('sends an administrator grading scale for the selected exam structure', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const exam = { id: 'exam', examTypeId: 1, year: 2026, currentStructureVersionId: 'layout' };
  const structure = { id: 'layout', version: 1, maxScore: 2, durationMinutes: 45, positions: [] };
  const type = { id: 1, subjectId: 1, code: 'OGE', name: 'ОГЭ' };
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([]));
    if (path === root + '/exam-types') return Response.json([type]);
    if (path === root + '/exams') return Response.json(page([exam]));
    if (path === root + '/exams/exam') return Response.json({ ...exam, structure });
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === root + '/exams/exam/scales') return Response.json(options?.method === 'POST' ? { id: 'scale' } : []);
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Assignments user={{ ...teacher, roles: ['ADMIN'] }} />);
  await user.click(await screen.findByRole('button', { name: 'Экзамены и темы' }));
  await user.click(await screen.findByRole('button', { name: 'ОГЭ · 2026' }));
  await user.click(await screen.findByRole('button', { name: 'Новая шкала' }));
  const dialog = within(screen.getByRole('dialog'));
  await user.type(dialog.getByLabelText('Название шкалы'), 'Основная');
  await user.type(dialog.getByLabelText('Оценки для первичных баллов от 0 до 2'), '2, 3, 5');
  await user.click(dialog.getByRole('button', { name: 'Сохранить шкалу' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const post = fetch.mock.calls.find(([path, options]) => path.endsWith('/scales') && options?.method === 'POST')?.[1];
  expect(JSON.parse(String(post?.body))).toEqual({ name: 'Основная', structureVersionId: 'layout', values: [
    { primaryScore: 0, schoolMark: 2 }, { primaryScore: 1, schoolMark: 3 }, { primaryScore: 2, schoolMark: 5 },
  ] });
});

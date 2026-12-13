import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { Assignments } from './Assignments';
import { HomeworkPublication } from './HomeworkPublication';
import { TaskText } from './TaskEditor';
import { StudentHomework } from './StudentHomework';
import type { StudentWork, WorkItem } from './submissionClient';

const root = '/assignment-api/data';
const teacher: Profile = { id: 'teacher', login: 'teacher', firstName: 'Анна', surname: 'Демо', patronymic: null,
  roles: ['TEACHER'], nameRequested: true, blocked: false };
const subject = { id: 1, name: 'Математика' };
const task = { id: 'task', subjectId: 1, versionId: 'v1', version: 1, statement: 'Сколько будет 2 + 2?',
  answerType: 'NUMBER', maxScore: 1, origin: 'PRIVATE', teacherId: 'teacher', topics: [], examPositions: [],
  images: [], answerConfig: {}, correctAnswer: { acceptedAnswers: ['4'] } };
const page = (items: unknown[]) => ({ items, nextCursor: null, hasMore: false });

it('keeps recipients from other roster pages and excludes a student enrolled in both selected courses', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const excluded = { studentId: 'excluded', displayName: 'Иван' };
  const retained = { studentId: 'retained', displayName: 'Мария' };
  const other = { studentId: 'other', displayName: 'Алексей' };
  const firstPage = { items: [excluded], nextCursor: 'next', hasMore: true };
  const base = '/education-api/data/courses';
  const homework = root + '/assignment-templates/draft';
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === base + '?scope=OWNED') return Response.json(page([
      { id: 'course', title: 'Демо Математика' }, { id: 'other-course', title: 'Другой курс' },
    ]));
    if (path === base + '/course/students' || path === base + '/course/students?limit=100') return Response.json(firstPage);
    if (path === base + '/course/students?limit=100&cursor=next') return Response.json(page([retained]));
    if (path === base + '/other-course/students?limit=100') return Response.json(page([excluded, other]));
    if (path === homework + '/publication-preview' || path === homework + '/publish') {
      expect(JSON.parse(String(options?.body))).toMatchObject({ courseIds: [], studentIds: ['other', 'retained'] });
      return Response.json(path.endsWith('/publish') ? { id: 'issued', recipientCount: 2 } : {
        recipientCount: 2, eligibleCount: 2, blockedStudents: [], alreadyAssignedStudents: [], invalidCourseIds: [], ineligibleStudentIds: [],
      });
    }
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const published = vi.fn();
  const user = userEvent.setup();
  render(<HomeworkPublication draft={{ id: 'draft', teacherId: 'teacher', title: 'Математика', description: null, subjectId: 1,
    revision: 1, taskCount: 1, maxScore: 1, publishable: true, items: null }} published={published} />);
  const course = await screen.findByRole('checkbox', { name: 'Демо Математика' });
  await user.click(course);
  await user.click(screen.getByRole('checkbox', { name: 'Другой курс' }));
  await user.click(screen.getByRole('button', { name: 'Ученики курса «Демо Математика»' }));
  await user.click(await screen.findByRole('checkbox', { name: 'Иван' }));
  await waitFor(() => expect(course).toBePartiallyChecked());
  expect(screen.getByRole('checkbox', { name: 'Иван' })).not.toBeChecked();
  await user.type(screen.getByLabelText('Дата сдачи'), '25122099');
  fireEvent.change(screen.getByLabelText('Время сдачи (местное)'), { target: { value: '18:00' } });
  await user.click(screen.getByRole('button', { name: 'Опубликовать' }));
  await waitFor(() => expect(published).toHaveBeenCalledWith({ id: 'issued', recipientCount: 2 }));
});

const workItem: WorkItem = {
  id: 'item', position: 1, statement: task.statement, maxScore: 4, answerType: 'NUMBER', answerConfig: {},
  images: [], attachments: [], answer: { body: null, revision: 0, updatedAt: null }, result: null,
};

it('reveals exam tasks after starting the timer and autosaves an answer', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const work: StudentWork = { id: 'exam-work', title: 'Пробный ЕГЭ', mode: 'EXAM', comment: null, status: 'NOT_STARTED',
    dueAt: '2099-12-25T18:00:00Z', durationMinutes: 12, serverTime: '2099-12-25T15:00:00Z',
    taskCount: 1, maxScore: 4, teacher: { id: 'teacher', displayName: 'Анна' },
    finalScore: null, automaticScore: null, teacherComment: null, canStart: true, canEdit: false, canSubmit: false, items: [] };
  const rootWork = root + '/submissions/exam-work';
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === rootWork) return Response.json(work);
    if (path === rootWork + '/start') return Response.json({ ...work, status: 'IN_PROGRESS', canStart: false, canEdit: true,
      canSubmit: true, effectiveDeadlineAt: '2099-12-25T15:12:00Z', items: [workItem] });
    if (path === rootWork + '/items/item/answer') return Response.json({ ...JSON.parse(String(options?.body)), revision: 1 });
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<StudentHomework id="exam-work" />);
  const start = await screen.findByRole('button', { name: 'Начать экзамен' });
  expect(screen.queryByText(task.statement)).not.toBeInTheDocument();
  await user.click(start);
  await user.click(screen.getByRole('button', { name: 'Запустить таймер' }));
  expect(await screen.findByRole('timer')).toHaveTextContent(/Осталось времени: 00:(12:00|11:59)/);
  await user.type(await screen.findByLabelText('Ответ'), '4');
  await waitFor(() => {
    const sent = fetch.mock.calls.find(([path]) => path === rootWork + '/items/item/answer')?.[1];
    expect(sent?.body).toBe(JSON.stringify({ body: { value: '4' }, expectedRevision: 0 }));
  });
});

it('saves an unsaved answer before the student confirms sending the homework', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const work: StudentWork = { id: 'work', title: 'Уравнения', comment: null, status: 'NOT_STARTED',
    dueAt: '2099-12-25T18:00:00Z', taskCount: 1, maxScore: 4, teacher: { id: 'teacher', displayName: 'Анна' },
    finalScore: null, automaticScore: null, teacherComment: null, canStart: true, canEdit: false, canSubmit: false, items: [workItem] };
  const rootWork = root + '/submissions/work';
  const answer = { body: { value: '4' }, revision: 1, updatedAt: '2026-12-08T15:00:00Z' };
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === rootWork) return Response.json(work);
    if (path === rootWork + '/start') return Response.json({ ...work, status: 'IN_PROGRESS', canStart: false, canEdit: true, canSubmit: true });
    if (path === rootWork + '/items/item/answer') {
      expect(JSON.parse(String(options?.body))).toEqual({ body: { value: '4' }, expectedRevision: 0 });
      return Response.json(answer);
    }
    if (path === rootWork + '/submit') return Response.json({ ...work, status: 'SUBMITTED', canStart: false,
      items: [{ ...workItem, answer }] });
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<StudentHomework id="work" />);
  await user.click(await screen.findByRole('button', { name: 'Начать работу' }));
  await user.type(await screen.findByLabelText('Ответ'), '4');
  await user.click(screen.getByRole('button', { name: 'Отправить на проверку' }));
  await user.click(screen.getByRole('button', { name: 'Отправить работу' }));
  await screen.findByText('Работа отправлена на проверку.');
  expect(fetch.mock.calls.map(([path]) => path).filter(path => path.startsWith(rootWork)).slice(-2))
    .toEqual([rootWork + '/items/item/answer', rootWork + '/submit']);
  expect(screen.queryByRole('button', { name: 'Отправить на проверку' })).not.toBeInTheDocument();
});

it('renders task Markdown with scoped image links and ignores external images', () => {
  const image = { id: 'fe5004c9-22db-4a56-ab6b-741bfae25a68', fileName: 'plot.png', downloadUrl: '/api/v1/tasks/task/versions/v1/images/file/content' };
  render(<TaskText text={`**График**\n\n![Рисунок][plot]\n\n[plot]: attachment:${image.id}\n\n![Внешнее](https://other.invalid/image.png)`} images={[image]} />);
  expect(screen.getByText('График').tagName).toBe('STRONG');
  expect(screen.getByRole('img', { name: 'Рисунок' })).toHaveAttribute('src', root + '/tasks/task/versions/v1/images/file/content');
  expect(screen.queryByRole('img', { name: 'Внешнее' })).not.toBeInTheDocument();
});

it('renders imported LaTeX in both the bank preview and the full task', async () => {
  const statement = 'Вычислите `\\(\\frac{3}{2}\\)` и $x^2$.\n\n$$\n\\sqrt{4}\n$$';
  const imported = { ...task, teacherId: null, statement, origin: 'IMPORTED', source: { code: 'MATH100', externalKey: 'math100:algebra10-11:2_2:1' } };
  vi.stubGlobal('fetch', vi.fn(async (path: string) => {
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([imported]));
    if (path === root + '/tasks/task') return Response.json(imported);
    throw new Error(`Unexpected request ${path}`);
  }));
  const { container } = render(<Assignments user={teacher} />);

  await screen.findByRole('button', { name: 'Открыть' });
  const preview = container.querySelector('.edu-task-preview');
  expect(preview?.querySelectorAll('math')).toHaveLength(3);
  expect(preview?.querySelector('mfrac')?.textContent).toBe('32');
  await userEvent.click(screen.getByRole('button', { name: 'Открыть' }));
  await waitFor(() => expect(container.querySelector('.edu-panel:not([hidden]) .katex-display msqrt')?.textContent).toBe('4'));
});

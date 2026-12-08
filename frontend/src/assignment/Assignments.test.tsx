import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import type { Profile } from '../api';
import { Assignments } from './Assignments';
import { TaskText } from './TaskEditor';
import { TaskImports } from './TaskImports';
import { StudentHomework } from './StudentHomework';
import { ReviewHomework } from './ReviewHomework';
import type { Review, StudentWork, WorkItem } from './submissionClient';

const root = '/assignment-api/data';
const teacher: Profile = { id: 'teacher', login: 'teacher', firstName: 'Анна', surname: 'Демо', patronymic: null,
  roles: ['TEACHER'], nameRequested: true, blocked: false };
const subject = { id: 1, name: 'Математика' };
const task = { id: 'task', subjectId: 1, versionId: 'v1', version: 1, statement: 'Сколько будет 2 + 2?',
  answerType: 'NUMBER', maxScore: 1, origin: 'PRIVATE', teacherId: 'teacher', topics: [], examPositions: [],
  images: [], answerConfig: {}, correctAnswer: { acceptedAnswers: ['4'] } };
const page = (items: unknown[]) => ({ items, nextCursor: null, hasMore: false });

it('creates a homework draft from the bank and publishes to an individually selected student', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const draft = { id: 'draft', teacherId: teacher.id, revision: 1, title: 'Уравнения', subjectId: 1, taskCount: 1,
    maxScore: 1, publishable: true, items: [{ id: 'item', taskId: task.id, taskVersionId: task.versionId,
      position: 1, maxScore: 1, statement: task.statement }] };
  const dueAt = new Date('2099-12-25T18:00').toISOString();
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([]));
    if (path === root + '/tasks?scope=AVAILABLE&subjectId=1&limit=10') return Response.json(page([task]));
    if (path === root + '/assignment-templates' && options?.method === 'GET') return Response.json(page([]));
    if (path === root + '/assignment-templates' && options?.method === 'POST') return Response.json(draft, { status: 201 });
    if (path === root + '/assignment-templates/draft') return Response.json(draft);
    if (path === '/education-api/data/courses?scope=OWNED') return Response.json(page([{ id: 'course', title: 'Математика' }]));
    if (path === '/education-api/data/courses/course/students') return Response.json(page([{ studentId: 'student', displayName: 'Иван' }]));
    if (path === root + '/assignment-templates/draft/publication-preview') return Response.json({
      recipientCount: 1, eligibleCount: 1, blockedStudents: [], alreadyAssignedStudents: [], invalidCourseIds: [], ineligibleStudentIds: [],
    });
    if (path === root + '/assignment-templates/draft/publish') return Response.json({ id: 'issued', recipientCount: 1 }, { status: 201 });
    if (path === root + '/assignments/issued') return Response.json({ ...draft, dueAt, recipientCount: 1, courses: [] });
    if (path === root + '/assignments/issued/submissions') return Response.json(page([]));
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Assignments user={teacher} />);
  await user.click(screen.getByRole('button', { name: 'Домашние задания' }));
  await user.click(screen.getByRole('button', { name: 'Новая домашка' }));
  await user.type(await screen.findByLabelText('Название'), draft.title);
  await user.click(screen.getByText('Добавить задачи из банка'));
  await user.click(await screen.findByRole('button', { name: 'Добавить задачу' }));
  await user.click(screen.getByRole('button', { name: 'Сохранить черновик' }));
  const issue = await screen.findByRole('button', { name: 'Выдать домашку' });
  expect(JSON.parse(String(fetch.mock.calls.find(([path, options]) =>
    path === root + '/assignment-templates' && options?.method === 'POST')?.[1]?.body)).items)
    .toEqual([{ taskVersionId: 'v1', position: 1, maxScore: 1 }]);
  await user.click(issue);
  await user.click(await screen.findByRole('button', { name: 'Ученики курса «Математика»' }));
  await user.click(await screen.findByRole('checkbox', { name: 'Иван' }));
  fireEvent.change(screen.getByLabelText('Срок сдачи по местному времени'), { target: { value: '2099-12-25T18:00' } });
  await user.click(screen.getByRole('button', { name: 'Проверить получателей' }));
  await screen.findByText('Найдено получателей: 1. Можно выдать: 1.');
  await user.click(screen.getByRole('button', { name: 'Опубликовать' }));
  await screen.findByText('Домашка выдана. Получателей: 1.');
  const sent = fetch.mock.calls.find(([path]) => path === root + '/assignment-templates/draft/publish')?.[1];
  expect(new Headers(sent?.headers).get('Idempotency-Key')).toBeTruthy();
  expect(JSON.parse(String(sent?.body))).toMatchObject({ expectedRevision: 1, courseIds: [], studentIds: ['student'], dueAt });
});

const workItem: WorkItem = {
  id: 'item', position: 1, statement: task.statement, maxScore: 4, answerType: 'NUMBER', answerConfig: {},
  images: [], attachments: [], answer: { body: null, revision: 0, updatedAt: null }, result: null,
};

it('publishes a filled exam position with a compatible scale and attempt duration', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const exam = { id: 'exam', year: 2027, examTypeId: 1 };
  const layout = { id: 'structure', version: 1, durationMinutes: 12, maxScore: 2,
    positions: [{ id: 'slot', position: 1, maxScore: 2, checkMode: 'AUTOMATIC', topics: [] }] };
  const draft = { id: 'exam-draft', teacherId: teacher.id, revision: 1, title: 'Пробный ЕГЭ', subjectId: 1,
    examDefinitionId: exam.id, examStructureVersionId: layout.id, taskCount: 1, maxScore: 2, publishable: true,
    items: [{ id: 'item', taskId: task.id, taskVersionId: task.versionId, position: 1, maxScore: 2, statement: task.statement, examPositionId: 'slot' }] };
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === '/api/v1/auth/csrf') return Response.json({});
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([]));
    if (path === root + '/exam-types?subjectId=1') return Response.json([{ id: 1, name: 'ЕГЭ', subjectId: 1 }]);
    if (path === root + '/exams') return Response.json(page([exam]));
    if (path === root + '/exams/exam/structures') return Response.json(page([layout]));
    if (path === root + '/exams/exam/structures/structure') return Response.json(layout);
    if (path === root + '/exams/exam/structures/structure/scales') return Response.json([{ id: 'scale', name: 'Шкала ЕГЭ', version: 1 }]);
    if (path === root + '/tasks?scope=AVAILABLE&subjectId=1&limit=10&examStructureVersionId=structure&position=1')
      return Response.json(page([task]));
    if (path === root + '/assignment-templates' && options?.method === 'GET') return Response.json(page([]));
    if (path === root + '/assignment-templates' && options?.method === 'POST') {
      expect(JSON.parse(String(options.body))).toMatchObject({ examStructureVersionId: 'structure',
        items: [{ taskVersionId: 'v1', examPositionId: 'slot', position: 1, maxScore: 2 }] });
      return Response.json(draft, { status: 201 });
    }
    if (path === root + '/assignment-templates/exam-draft') return Response.json(draft);
    if (path === '/education-api/data/courses?scope=OWNED') return Response.json(page([{ id: 'course', title: 'Курс ЕГЭ' }]));
    if (path === root + '/assignment-templates/exam-draft/publication-preview') return Response.json({
      recipientCount: 1, eligibleCount: 1, blockedStudents: [], alreadyAssignedStudents: [], invalidCourseIds: [], ineligibleStudentIds: [],
    });
    if (path === root + '/assignment-templates/exam-draft/publish') {
      expect(JSON.parse(String(options?.body))).toMatchObject({ mode: 'EXAM', scaleVersionId: 'scale', durationMinutes: 15 });
      return Response.json({ id: 'exam-issued', recipientCount: 1 }, { status: 201 });
    }
    if (path === root + '/assignments/exam-issued') return Response.json({ ...draft, mode: 'EXAM', durationMinutes: 15,
      dueAt: '2099-12-25T18:00:00Z', recipientCount: 1, courses: [] });
    if (path === root + '/assignments/exam-issued/submissions') return Response.json(page([]));
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Assignments user={teacher} />);
  await user.click(screen.getByRole('button', { name: 'Домашние задания' }));
  await user.click(screen.getByRole('button', { name: 'Новый пробник' }));
  await user.type(await screen.findByLabelText('Название'), draft.title);
  await user.click(await screen.findByRole('button', { name: 'ЕГЭ · 2027' }));
  await user.click(await screen.findByRole('button', { name: /Версия 1/ }));
  await user.click(screen.getByText('Добавить задачи из банка'));
  await user.click(await screen.findByRole('button', { name: 'Добавить задачу' }));
  await user.click(screen.getByRole('button', { name: 'Сохранить черновик' }));
  await user.click(await screen.findByRole('button', { name: 'Выдать вариант' }));
  await user.click(await screen.findByRole('checkbox', { name: 'Курс ЕГЭ' }));
  await user.type(screen.getByLabelText('Длительность попытки, мин.'), '15');
  fireEvent.change(screen.getByLabelText('Срок сдачи по местному времени'), { target: { value: '2099-12-25T18:00' } });
  await user.click(screen.getByRole('button', { name: 'Проверить получателей' }));
  await screen.findByText('Найдено получателей: 1. Можно выдать: 1.');
  await user.click(screen.getByRole('button', { name: 'Опубликовать' }));
  await screen.findByText('Пробный экзамен · 15 мин. с начала попытки');
});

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

it('lets the teacher enter a manual score and publish a review with the latest revision', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const manual = { ...workItem, answerType: 'FILES' as const, result: { automaticScore: null, manualScore: null,
    effectiveScore: null, comment: null, correctAnswer: null, explanation: null } };
  const review: Review = { id: 'work', title: 'Уравнения', assignmentId: 'issued', status: 'SUBMITTED',
    submittedAt: '2026-12-08T15:00:00Z', student: { id: 'student', displayName: 'Иван' }, maxScore: 4, finalScore: null,
    automaticScore: 0, draftScore: 0, teacherComment: null, reviewRevision: 0, canPublish: false, items: [manual] };
  const graded = { ...review, status: 'IN_REVIEW', reviewRevision: 2, draftScore: 3, canPublish: true,
    items: [{ ...manual, result: { ...manual.result, manualScore: 3, effectiveScore: 3, comment: 'Верный ход' } }] };
  const path = root + '/submissions/work';
  const fetch = vi.fn(async (url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/csrf') return Response.json({});
    if (url === path + '/review') return Response.json(review);
    if (url === path + '/review/start') return Response.json({ ...review, status: 'IN_REVIEW', reviewRevision: 1 });
    if (url === path + '/items/item/grade') {
      expect(JSON.parse(String(options?.body))).toMatchObject({ expectedReviewRevision: 1, manualScore: 3, comment: 'Верный ход' });
      return Response.json(graded);
    }
    if (url === path + '/review/publish') {
      expect(JSON.parse(String(options?.body))).toEqual({ expectedReviewRevision: 2 });
      return Response.json({ ...graded, status: 'REVIEWED', finalScore: 3, reviewRevision: 3, canPublish: false });
    }
    throw new Error(`Unexpected request ${url}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<ReviewHomework id="work" />);
  await user.click(await screen.findByRole('button', { name: 'Начать проверку' }));
  expect(await screen.findByRole('button', { name: 'Опубликовать результат' })).toBeDisabled();
  await user.type(screen.getByLabelText('Баллы за задачу 1'), '3');
  await user.type(screen.getByLabelText('Комментарий к задаче 1'), 'Верный ход');
  await user.click(screen.getByRole('button', { name: 'Опубликовать результат' }));
  await screen.findByText('Результат опубликован.');
  expect(screen.getByText(/Итог: 3 из 4/)).toBeInTheDocument();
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
  const imported = { ...task, statement, origin: 'IMPORTED', source: { code: 'MATH100', externalKey: 'math100:algebra10-11:2_2:1' } };
  vi.stubGlobal('fetch', vi.fn(async (path: string) => {
    if (path === root + '/subjects') return Response.json([subject]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([imported]));
    if (path === root + '/tasks/task') return Response.json(imported);
    throw new Error(`Unexpected request ${path}`);
  }));
  const { container } = render(<Assignments user={{ ...teacher, roles: ['STUDENT'] }} />);

  await screen.findByRole('button', { name: 'Открыть' });
  const preview = container.querySelector('.edu-task-preview');
  expect(preview?.querySelectorAll('math')).toHaveLength(3);
  expect(preview?.querySelector('mfrac')?.textContent).toBe('32');
  await userEvent.click(screen.getByRole('button', { name: 'Открыть' }));
  await waitFor(() => expect(container.querySelector('.edu-panel:not([hidden]) .katex-display msqrt')?.textContent).toBe('4'));
});

it('runs Math100 without a saved set and configures both imports for mathematics', async () => {
  document.cookie = 'XSRF-TOKEN=test-csrf; path=/';
  const sources = [
    { id: 11, code: 'LARIN', name: 'Варианты Александра Ларина', enabled: true },
    { id: 12, code: 'RESHUEGE', name: 'РЕШУ ЕГЭ', enabled: true },
    { id: 13, code: 'FILE', name: 'Загрузка файла', enabled: true },
    { id: 14, code: 'MATH100', name: 'Math100', enabled: false },
  ];
  let queued = false;
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path === root + '/subjects') return Response.json([subject, { id: 2, name: 'Физика' }]);
    if (path === root + '/tasks/variants') return Response.json([]);
    if (path === root + '/tasks?scope=AVAILABLE') return Response.json(page([]));
    if (path === root + '/import-sources') return Response.json(page(sources));
    if (path === root + '/import-configs' && options?.method === 'POST') return Response.json({ id: 'new-config' });
    if (path === root + '/import-sources/math100/run' && options?.method === 'POST') {
      queued = true;
      return Response.json({ jobId: 'math100-job', status: 'PENDING' }, { status: 202 });
    }
    if (path === root + '/import-configs') return Response.json(page([]));
    if (path === root + '/import-jobs') return Response.json(page(queued ? [{
      id: 'math100-job', sourceId: 14, status: 'PENDING', createdAt: '2026-12-08T06:00:00Z',
      createdCount: 0, updatedCount: 0, skippedCount: 0, failedCount: 0,
    }] : []));
    if (path === '/api/v1/auth/csrf') return Response.json({});
    throw new Error(`Unexpected request ${path}`);
  });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<Assignments user={{ ...teacher, roles: ['ADMIN'] }} />);
  await user.click(screen.getByRole('button', { name: 'Импорт' }));
  const fileButton = screen.getByRole('button', { name: 'Загрузить задачи из JSON' });
  const math100Button = screen.getByRole('button', { name: 'Настроить импорт Math100' });
  await waitFor(() => expect(math100Button).toBeEnabled());
  expect(fileButton).toBeEnabled();
  expect(screen.queryByText('Источники импорта')).not.toBeInTheDocument();
  expect(screen.queryByText('РЕШУ ЕГЭ')).not.toBeInTheDocument();
  expect(screen.queryByText(/Ларин/)).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox')).not.toBeInTheDocument();

  await user.click(screen.getByRole('button', { name: 'Запустить парсинг Math100' }));
  expect(await screen.findByText('В очереди · Math100')).toBeVisible();
  expect(fetch.mock.calls.filter(([, options]) => options?.method === 'POST')).toEqual([
    [root + '/import-sources/math100/run', expect.objectContaining({
      headers: expect.objectContaining({ 'Idempotency-Key': expect.any(String) }),
    })],
  ]);

  await user.click(fileButton);
  const file = within(screen.getByRole('dialog'));
  expect(file.queryByRole('combobox')).not.toBeInTheDocument();
  await user.type(file.getByLabelText('Название'), 'JSON');
  const upload = new File(['[1]'], 'tasks.json', { type: 'application/json' });
  Object.defineProperty(upload, 'text', { value: async () => '[1]' });
  await user.upload(file.getByLabelText('Загрузить файл JSON'), upload);
  await waitFor(() => expect(file.getByLabelText('Задачи в JSON')).toHaveValue('[1]'));
  await user.click(file.getByRole('button', { name: 'Сохранить набор' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  await user.click(math100Button);
  const math100 = within(screen.getByRole('dialog'));
  expect(math100.queryByRole('combobox')).not.toBeInTheDocument();
  await user.type(math100.getByLabelText(/Код темы/), '2_2');
  await user.click(math100.getByRole('button', { name: 'Сохранить набор' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  const payloads = fetch.mock.calls.filter(([path, options]) => path === root + '/import-configs' && options?.method === 'POST')
    .map(([, options]) => JSON.parse(String(options?.body)));
  expect(payloads).toMatchObject([
    { sourceId: 13, subjectId: 1, config: { tasks: [1] } },
    { sourceId: 14, subjectId: 1, config: { tasks: null, math100Topic: '2_2' } },
  ]);
});

it('counts a Math100 catalogue failure and shows its explanation above the code', async () => {
  vi.stubGlobal('fetch', vi.fn(async (path: string) => {
    if (path === root + '/import-sources') {
      return Response.json(page([{ id: 14, code: 'MATH100', name: 'Math100' }]));
    }
    if (path === root + '/import-configs') return Response.json(page([]));
    if (path === root + '/import-jobs') return Response.json(page([{
      id: 'failed-math100', sourceId: 14, status: 'FAILED', createdAt: '2026-12-08T06:08:15Z',
      createdCount: 0, updatedCount: 0, skippedCount: 0, failedCount: 0, errorCode: 'MATH100_IMPORT_FAILED',
    }]));
    if (path === root + '/import-jobs/failed-math100/errors') return Response.json(page([{
      id: 1, externalKey: null, errorCode: 'MATH100_IMPORT_FAILED', message: 'Could not load Math100 page /algebra10-11/',
    }]));
    throw new Error(`Unexpected request ${path}`);
  }));
  render(<TaskImports />);

  expect(await screen.findByText(/Ошибок 1$/)).toBeVisible();
  await userEvent.click(screen.getByRole('button', { name: 'Ошибки' }));
  const dialog = within(screen.getByRole('dialog'));
  const explanation = await dialog.findByText('Не удалось загрузить страницу Math100 /algebra10-11/.');
  const code = dialog.getByText('MATH100_IMPORT_FAILED');
  expect(explanation.tagName).toBe('STRONG');
  expect(code.tagName).toBe('SMALL');
  expect(explanation.nextElementSibling).toBe(code);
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

'use client';

import { useCallback, useEffect, useState } from 'react';
import { api, csrfToken } from '../api';

export type Page<T> = { items: T[]; nextCursor: string | null; hasMore: boolean };
export type Course = { id: string; title: string; teacherId: string; meetingUrl: string | null; chatMode: 'NORMAL' | 'ANNOUNCEMENTS' };
export type Student = { studentId: string; displayName: string; blocked: boolean; canSendMessages: boolean };
export type Lesson = {
  courseId: string; kind: 'SINGLE' | 'RECURRING'; singleLessonId: string | null; seriesId: string | null;
  originalDate: string | null; startsAt: string; endsAt: string;
};
export type Calendar = { month: string; lessons: Lesson[] };
export type Series = { id: string; startDate: string; weekdays: number[]; startTime: string; durationMinutes: number; stopFromDate: string | null };
export type Material = { id: string; name: string; folderId: string | null; contentType: string; sizeBytes: number; downloadUrl?: string };
export type Folder = { id: string; name: string; parentId: string | null };
export type LibraryContents = { folders: Folder[]; files: Material[] };
export type ChatAttachment = { id: string; fileName: string; contentType: string; sizeBytes: number; downloadUrl: string };
export type ChatMessage = { id: string; text: string | null; author: { id: string; displayName: string; role: string }; createdAt: string; announcement: boolean; attachments: ChatAttachment[] };
export type ChatHistory = { messages: ChatMessage[]; nextCursor: string | null; hasMore: boolean; canSendMessages: boolean };
export type Conflict = { subjectType: string; startsAt: string; endsAt: string };

const rest = '/education-api/data';
export const lessonDurationMessage = 'Занятие должно длиться от 5 до 300 минут.';

export class EducationError extends Error {
  constructor(message: string, readonly status: number, readonly code?: string, readonly conflicts: Conflict[] = []) { super(message); }
}

export async function request<T>(path: string, method = 'GET', value?: unknown, signal?: AbortSignal, idempotencyKey?: string): Promise<T> {
  const url = /^\/(?:education-api\/chat|assignment-api|api\/v1)\//.test(path) ? path : rest + path;
  async function send() {
    const headers: Record<string, string> = {};
    if (method !== 'GET') headers['X-XSRF-TOKEN'] = await csrfToken();
    if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
    const multipart = value instanceof FormData;
    if (!multipart && value !== undefined) headers['Content-Type'] = 'application/json';
    return fetch(url, { method, headers, signal, cache: 'no-store', body: multipart ? value : JSON.stringify(value) });
  }
  let result = await send();
  if (result.status === 401) {
    await api.session();
    result = await send();
  }
  if (!result.ok) {
    const body = await result.json().catch(() => ({}));
    const translations: Record<string, string> = {
      MATERIAL_IN_USE: 'Файл используется в задании и пока недоступен для удаления.',
      ALREADY_ENROLLED: 'Ученик уже зачислен на курс.',
      STUDENT_BLOCKED: 'Этот ученик заблокирован.',
      CHAT_SEND_FORBIDDEN: 'Отправка сообщений в этом курсе ограничена.',
      INVALID_ATTACHMENT: 'Вложение недоступно. Прикрепите файл заново.',
      INVALID_MESSAGE: 'Проверьте текст сообщения и вложения.',
      FILE_TOO_LARGE: 'Файл превышает допустимый размер.',
      UNSUPPORTED_MEDIA_TYPE: 'Этот формат файла не поддерживается.',
      TASK_VERSION_CONFLICT: 'Задание уже обновлено. Откройте актуальную версию.',
      STRUCTURE_VERSION_CONFLICT: 'Структура экзамена уже обновлена. Откройте актуальную версию.',
      SCALE_VERSION_CONFLICT: 'Шкала уже обновлена. Откройте актуальную версию.',
      INVALID_ANSWER_FORMAT: 'Проверьте варианты и формат правильного ответа.',
      EXAM_POSITION_MISMATCH: 'Проверьте предмет, тип проверки и баллы для позиций экзамена.',
      IMPORT_SOURCE_DISABLED: 'Включите источник перед запуском.',
      IMPORT_ALREADY_RUNNING: 'Для этого источника уже выполняется импорт.',
      FIPI_UNAVAILABLE: 'Каталог ФИПИ временно недоступен. Можно открыть его на сайте ФИПИ.',
      TASK_ALREADY_SOLVED: 'Ответ на это задание уже сдан.',
      TEMPLATE_REVISION_CONFLICT: 'Черновик уже изменили. Откройте его заново.',
      TASK_NOT_AVAILABLE: 'Одно из заданий больше недоступно. Проверьте состав домашки.',
      DUPLICATE_TASK: 'Каждое задание можно добавить только один раз.',
      EMPTY_HOMEWORK: 'Добавьте хотя бы одно задание.',
      INVALID_DEADLINE: 'Укажите срок сдачи в будущем.',
      INVALID_RECIPIENTS: 'Состав получателей изменился. Проверьте его заново.',
      RECIPIENT_CONFLICT: 'Состав получателей изменился. Проверьте его заново.',
      RECIPIENT_LIMIT: 'Можно выдать домашку максимум 500 ученикам.',
      NO_RECIPIENTS: 'Выберите хотя бы одного доступного ученика.',
      IDEMPOTENCY_KEY_REUSED: 'Параметры публикации изменились. Проверьте получателей и повторите.',
      DEADLINE_EXPIRED: 'Время сдачи истекло. Обновите работу, чтобы увидеть её статус.',
      HOMEWORK_NOT_EDITABLE: 'Редактирование работы недоступно. Обновите её статус.',
      ANSWER_REVISION_CONFLICT: 'Ответ изменился в другой вкладке. Обновите работу перед сохранением.',
      REVIEW_REVISION_CONFLICT: 'Проверка изменилась в другой вкладке. Откройте её заново.',
      REVIEW_NOT_STARTED: 'Сначала начните проверку.',
      INVALID_GRADE: 'Баллы должны быть в пределах максимума задания.',
      UNGRADED_ITEMS: 'Оцените все задания с ручной проверкой.',
      ATTACHMENT_LIMIT: 'Превышен лимит файлов для задания или всей работы.',
      UNSUPPORTED_FILE_TYPE: 'Проверьте формат файла. Для решения подходят JPEG, PNG, WebP и PDF.',
      INVALID_EXAM_STRUCTURE: 'Выберите структуру экзамена для этого предмета.',
      INCOMPLETE_EXAM: 'Заполните все позиции структуры экзамена.',
      INVALID_EXAM_SCALE: 'Выберите шкалу для этой версии структуры экзамена.',
      INVALID_EXAM_DURATION: 'Длительность экзамена должна быть от 1 до 1440 минут.',
      INVALID_LESSON_TIME: lessonDurationMessage,
    };
    throw new EducationError(translations[body.code] || (result.status === 404 ? 'Данные больше недоступны.'
      : result.status === 403 ? 'У вас нет доступа к этому действию.' : body.detail || body.error || 'Не удалось выполнить запрос.'),
      result.status, body.code, body.conflicts);
  }
  const text = result.status === 204 ? '' : await result.text();
  return (text && result.headers.get('Content-Type')?.includes('json') ? JSON.parse(text) : text || undefined) as T;
}

export function download(path: string) { return rest + path.replace(/^\/api\/v1/, ''); }

export function describe(error: unknown) { return error instanceof Error ? error.message : 'Не удалось выполнить запрос.'; }

export function useResource<T>(path: string | null) {
  const [version, setVersion] = useState(0);
  const [state, setState] = useState<{ path: string; data?: T; error?: string }>();
  const reload = useCallback(() => setVersion(value => value + 1), []);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    void request<T>(path, 'GET', undefined, controller.signal).then(
      data => { if (!controller.signal.aborted) setState({ path, data }); },
      error => { if (!controller.signal.aborted) setState({ path, error: describe(error) }); },
    );
    return () => controller.abort();
  }, [path, version]);
  const current = state?.path === path ? state : undefined;
  return { data: current?.data, error: current?.error, loading: !!path && !current, reload };
}

export function useCursorPage<T>(path: string | null) {
  const [position, setPosition] = useState<{ path: string | null; trail: string[] }>();
  const trail = position?.path === path ? position.trail : [];
  const cursor = trail.at(-1);
  const resource = useResource<Page<T>>(path && cursor ? `${path}${path.includes('?') ? '&' : '?'}cursor=${encodeURIComponent(cursor)}` : path);
  return {
    ...resource,
    previous: trail.length ? () => setPosition({ path, trail: trail.slice(0, -1) }) : undefined,
    next: resource.data?.nextCursor ? () => {
      const next = resource.data?.nextCursor;
      if (next) setPosition({ path, trail: [...trail, next] });
    } : undefined,
    reset() { setPosition(undefined); resource.reload(); },
  };
}

export function useAction(done?: () => void) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function run(action: () => Promise<unknown>) {
    setBusy(true);
    setError('');
    try { await action(); done?.(); return true; }
    catch (failure) { setError(describe(failure)); return false; }
    finally { setBusy(false); }
  }
  return { run, busy, error };
}

export const moscow = 'Europe/Moscow';
const localDate = new Intl.DateTimeFormat('sv-SE', { timeZone: moscow, year: 'numeric', month: '2-digit', day: '2-digit' });
export function dayOf(value: string | Date) { return localDate.format(new Date(value)); }
export function clock(value: string | Date) {
  return new Intl.DateTimeFormat('ru-RU', { timeZone: moscow, hour: '2-digit', minute: '2-digit' }).format(new Date(value));
}
export function displayDay(value: string | Date) {
  return new Intl.DateTimeFormat('ru-RU', { timeZone: moscow, day: 'numeric', month: 'long' }).format(new Date(value));
}
export function monthName(month: string) {
  return new Intl.DateTimeFormat('ru-RU', { timeZone: 'UTC', month: 'long', year: 'numeric' })
    .format(new Date(`${month}-01T00:00:00Z`)).replace(/\sг\.$/, '').replace(/^./u, first => first.toLocaleUpperCase('ru-RU'));
}
export function bytes(size: number) {
  return size < 1000 ? `${size} Б` : size < 1000000 ? `${Math.round(size / 1000)} КБ` : `${(size / 1000000).toFixed(1)} МБ`;
}

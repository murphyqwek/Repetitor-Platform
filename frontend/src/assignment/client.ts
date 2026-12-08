import { request, useResource } from '../education/client';

export type CheckMode = 'AUTOMATIC' | 'MANUAL';
export type Subject = { id: number; name: string };
export type ExamType = Subject & { code: string; subjectId: number };
export type Topic = Subject & { subjectId: number; isActive: boolean };
export type Position = { id: string; position: number; maxScore: number; checkMode: CheckMode; topics: Subject[] };
export type Structure = { id: string; version: number; durationMinutes: number; maxScore: number; positions: Position[] };
export type Exam = { id: string; examTypeId: number; year: number; currentStructureVersionId: string };
export type ExamDetail = Exam & { structure: Structure };
export type Scale = { id: string; name: string; currentVersionId: string };
export type StructureScale = { id: string; name: string; version: number };
export type ScaleValue = { primaryScore: number; testScore?: number | null; schoolMark?: number | null };
export type ScaleVersion = { id: string; version: number; structureVersionId: string; values: ScaleValue[] };
export type ScaleDetail = Scale & { version: ScaleVersion };
export const answerNames = {
  TEXT: 'Текст', NUMBER: 'Число', SINGLE_CHOICE: 'Один вариант', MULTIPLE_CHOICE: 'Несколько вариантов',
  MATCHING: 'Соответствия', FILES: 'Ручная проверка',
};
export type AnswerType = keyof typeof answerNames;
export type Task = {
  id: string; subjectId: number; versionId: string; version: number; statement: string;
  answerType: AnswerType; maxScore: number; origin: 'PRIVATE' | 'IMPORTED'; topics: Subject[];
  source?: { code: string; externalKey: string } | null;
};
export const taskSourceNames: Record<string, string> = {
  FIPI: 'ФИПИ', MATH100: 'Math100', RESHUEGE: 'РЕШУ ЕГЭ', LARIN: 'Александр Ларин', FILE: 'Импорт из файла',
};
export type AnswerOption = { id: string; text: string };
export type TaskImage = { id: string; fileName: string; downloadUrl: string };
export type TaskDetail = Task & {
  teacherId: string | null; explanation?: string; answerConfig: { options?: AnswerOption[]; keys?: string[] };
  correctAnswer?: Record<string, unknown>; images: TaskImage[];
  examPositions: { id: string; examDefinitionId: string; structureVersionId: string; position: number }[];
};
export type TaskVersion = { id: string; version: number; current: boolean; createdAt: string };
export type Receipt = { id: string; versionId: string; version: number; publicationState: string };

const root = '/assignment-api/data';
export function assignmentPath(path: string) { return root + path; }
export function assignmentLink(path: string) { return assignmentPath(path.replace(/^\/api\/v1(?=\/)/, '')); }
export function assignment<T>(path: string, method = 'GET', body?: unknown, idempotencyKey?: string) {
  return request<T>(assignmentPath(path), method, body, undefined, idempotencyKey);
}
export function useAssignment<T>(path: string | null) { return useResource<T>(path ? assignmentPath(path) : null); }

export function withQuery(path: string, values: Record<string, string | number | boolean | undefined>) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(values)) {
    if (value !== '' && value !== undefined) params.set(key, String(value));
  }
  return params.size ? `${path}?${params}` : path;
}

export function formString(form: FormData, key: string) { return String(form.get(key) || '').trim(); }

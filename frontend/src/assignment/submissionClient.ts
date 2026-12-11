import type { AnswerOption, AnswerType, TaskImage } from './client';

export type Status = 'NOT_STARTED' | 'IN_PROGRESS' | 'SUBMITTED' | 'IN_REVIEW' | 'REVIEWED' | 'MISSED';
export const statusNames: Record<Status, string> = {
  NOT_STARTED: 'Назначено', IN_PROGRESS: 'В процессе', SUBMITTED: 'Отправлено на проверку',
  IN_REVIEW: 'На проверке', REVIEWED: 'Проверено', MISSED: 'Срок пропущен',
};
export const studentStatusNames: Record<Status, string> = {
  ...statusNames, NOT_STARTED: 'Не начато', SUBMITTED: 'На проверке',
};
export type Body = Record<string, string | string[]>;
type Person = { id: string; displayName: string };
export type Attachment = TaskImage & { sizeBytes: number; position: number };
export type Answer = { body: Body | null; revision: number; updatedAt: string | null };
export type Grade = {
  automaticScore: number | null; manualScore: number | null; effectiveScore: number | null;
  comment: string | null; correctAnswer: Body | { acceptedAnswers: string[] } | null; explanation: string | null;
};
export type WorkItem = {
  id: string; position: number; statement: string; maxScore: number; answerType: AnswerType;
  answerConfig: { options?: AnswerOption[]; keys?: string[] }; images: TaskImage[]; attachments: Attachment[];
  answer: Answer; result: Grade | null;
};
export type StudentWork = {
  id: string; title: string; comment: string | null; status: Status; dueAt: string; taskCount: number; maxScore: number;
  mode?: 'HOMEWORK' | 'EXAM'; serverTime?: string; effectiveDeadlineAt?: string; durationMinutes?: number | null;
  testScore?: number | null; schoolMark?: number | null;
  teacher: Person; finalScore: number | null; automaticScore: number | null; teacherComment: string | null;
  canStart: boolean; canEdit: boolean; canSubmit: boolean; items: WorkItem[];
};
export type ReviewRow = {
  id: string; assignmentId: string; title: string; student: Person; status: Status; submittedAt: string;
  maxScore: number; finalScore: number | null; mode?: 'HOMEWORK' | 'EXAM';
};
export type Review = ReviewRow & {
  automaticScore: number; draftScore: number; teacherComment: string | null; reviewRevision: number; canPublish: boolean;
  testScore?: number | null; schoolMark?: number | null; items: WorkItem[];
};

export function convertedScore(result: { testScore?: number | null; schoolMark?: number | null }) {
  if (result.testScore != null) return `Тестовые баллы: ${result.testScore}.`;
  if (result.schoolMark != null) return `Оценка по шкале: ${result.schoolMark}.`;
  return '';
}

export const homeworkDate = (value: string) => new Date(value).toLocaleString('ru-RU', { dateStyle: 'medium', timeStyle: 'short' });

export function formatAnswer(item: WorkItem, body: Body | null): string {
  if (!body) return '';
  if (Array.isArray(body.acceptedAnswers) && (item.answerType === 'TEXT' || item.answerType === 'NUMBER'))
    return body.acceptedAnswers.join(' / ');
  const option = (id: string) => item.answerConfig.options?.find(value => value.id === id)?.text ?? id;
  switch (item.answerType) {
    case 'SINGLE_CHOICE': {
      const selected = body.optionId ?? body.correctOptionId;
      return typeof selected === 'string' ? option(selected) : '';
    }
    case 'MULTIPLE_CHOICE': {
      const selected = body.optionIds ?? body.correctOptionIds;
      return Array.isArray(selected) ? selected.map(option).join(', ') : '';
    }
    case 'MATCHING':
      return (item.answerConfig.keys ?? []).filter(key => body[key]).map(key => `${key} → ${body[key]}`).join(', ');
    default: return typeof body.value === 'string' ? body.value : '';
  }
}

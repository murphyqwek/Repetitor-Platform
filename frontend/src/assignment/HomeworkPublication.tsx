'use client';

import { useRef, useState, type FormEvent } from 'react';
import { type Course, type Student, useAction, useCursorPage } from '../education/client';
import { Actions, CursorButtons, Feedback, Field, Loading } from '../education/controls';
import { assignment, formString, type Structure, type StructureScale, useAssignment } from './client';
import type { Draft } from './Homework';

type Choice = { id: string; label: string };
type Recipient = { studentId: string; displayName: string };
type Preview = {
  recipientCount: number; eligibleCount: number; blockedStudents: Recipient[]; alreadyAssignedStudents: Recipient[];
  invalidCourseIds: string[]; ineligibleStudentIds: string[];
};
type Receipt = { id: string; recipientCount: number };

export function HomeworkPublication({ draft, published }: { draft: Draft; published: (receipt: Receipt) => void }) {
  const [courses, setCourses] = useState<Choice[]>([]);
  const [students, setStudents] = useState<Choice[]>([]);
  const [roster, setRoster] = useState<Course>();
  const [preview, setPreview] = useState<Preview>();
  const [skipBlocked, setSkipBlocked] = useState(false);
  const [skipAssigned, setSkipAssigned] = useState(false);
  const [mode, setMode] = useState(draft.examStructureVersionId ? 'EXAM' : 'HOMEWORK');
  const [scale, setScale] = useState('');
  const structurePath = draft.examDefinitionId && draft.examStructureVersionId
    ? `/exams/${draft.examDefinitionId}/structures/${draft.examStructureVersionId}` : null;
  const structure = useAssignment<Structure>(structurePath);
  const scales = useAssignment<StructureScale[]>(structurePath ? structurePath + '/scales' : null);
  const courseList = useCursorPage<Course>('/courses?scope=OWNED');
  const rosterList = useCursorPage<Student>(roster ? `/courses/${roster.id}/students` : null);
  const check = useAction();
  const publish = useAction();
  const keys = useRef(new Map<string, string>());
  const selection = { courseIds: courses.map(row => row.id).sort(), studentIds: students.map(row => row.id).sort() };
  const busy = check.busy || publish.busy;
  const selectedScale = scale || scales.data?.[0]?.id;
  const canPublish = draft.publishable && (!structurePath || !!selectedScale) && preview && preview.eligibleCount > 0 &&
    !preview.invalidCourseIds.length && !preview.ineligibleStudentIds.length &&
    (!preview.blockedStudents.length || skipBlocked) && (!preview.alreadyAssignedStudents.length || skipAssigned);
  const path = '/assignment-templates/' + draft.id;

  function invalidate() { setPreview(undefined); setSkipBlocked(false); setSkipAssigned(false); }
  function updateCourses(choice: Choice) { setCourses(toggle(courses, choice)); invalidate(); }
  function updateStudents(choice: Choice) { setStudents(toggle(students, choice)); invalidate(); }
  function checkSelection() {
    invalidate();
    void check.run(async () => setPreview(await assignment<Preview>(path + '/publication-preview', 'POST', selection)));
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canPublish || busy) return;
    const form = new FormData(event.currentTarget);
    const dueAt = new Date(formString(form, 'dueAt'));
    const duration = formString(form, 'duration');
    void publish.run(async () => {
      if (!Number.isFinite(dueAt.getTime())) throw new Error('Укажите срок сдачи.');
      const body = {
        ...selection, title: formString(form, 'title'), comment: formString(form, 'comment') || null,
        expectedRevision: draft.revision, mode, dueAt: dueAt.toISOString(),
        durationMinutes: mode === 'EXAM' && duration ? Number(duration) : undefined, scaleVersionId: selectedScale,
        skipAlreadyAssigned: skipAssigned, skipBlockedStudents: skipBlocked,
      };
      const payload = JSON.stringify(body);
      const key = keys.current.get(payload) ?? crypto.randomUUID();
      keys.current.set(payload, key);
      published(await assignment<Receipt>(path + '/publish', 'POST', body, key));
    });
  }

  return <form className="edu-form-stack" onSubmit={submit}>
    <h2>{structurePath ? 'Выдать экзаменационный вариант' : 'Выдать домашку'}</h2>
    <div className="edu-fields-grid">
      <Field label="Название"><input name="title" defaultValue={draft.title} maxLength={255} required /></Field>
      <Field label="Срок сдачи по местному времени"><input name="dueAt" type="datetime-local" required /></Field>
    </div>
    {structurePath && <>
      <div className="edu-fields-grid">
        <Field label="Режим работы"><select value={mode} onChange={event => setMode(event.target.value)}>
          <option value="EXAM">Пробный экзамен с таймером</option><option value="HOMEWORK">Домашнее задание</option>
        </select></Field>
        <Field label="Шкала оценивания"><select value={selectedScale ?? ''} onChange={event => setScale(event.target.value)} required>
          <option value="" disabled>Выберите шкалу</option>
          {scales.data?.map(row => <option key={row.id} value={row.id}>{row.name} · версия {row.version}</option>)}
        </select></Field>
        {mode === 'EXAM' && <Field label="Длительность попытки, мин."><input name="duration" type="number" min={1} max={1440}
          placeholder={structure.data?.durationMinutes?.toString()} /></Field>}
      </div>
      {mode === 'EXAM' && <p className="edu-muted">Таймер начнётся после старта. Общий дедлайн может сократить время попытки.</p>}
      {scales.data?.length === 0 && <p className="edu-muted">Для этой версии структуры пока нет шкалы. Её можно добавить в каталоге экзаменов.</p>}
      <Feedback message={structure.error || scales.error} />
    </>}
    <Field label="Комментарий ученикам"><textarea name="comment" rows={2} maxLength={4000} /></Field>
    <fieldset className="edu-form-stack" disabled={busy}>
      <legend>Получатели</legend>
      <p className="edu-muted">Выберите целые курсы или откройте список учеников курса для индивидуальной выдачи.</p>
      <div className="edu-inline">{courses.map(course => <button key={course.id} type="button" className="edu-button"
        onClick={() => updateCourses(course)} aria-label={`Убрать курс «${course.label}»`}>{course.label} ×</button>)}
      {students.map(student => <button key={student.id} type="button" className="edu-button"
        onClick={() => updateStudents(student)} aria-label={`Убрать ученика «${student.label}»`}>{student.label} ×</button>)}</div>
      <Feedback message={courseList.error || rosterList.error} />
      {courseList.loading && <Loading />}
      {courseList.data?.items.length === 0 && <p className="edu-muted">У вас пока нет курсов.</p>}
      {courseList.data?.items.map(course => {
        const checked = courses.some(row => row.id === course.id);
        return <div key={course.id} className="edu-row">
          <label className="edu-inline edu-grow"><input type="checkbox" checked={checked} disabled={!checked && courses.length >= 20}
            onChange={() => updateCourses({ id: course.id, label: course.title })} />{course.title}</label>
          <button type="button" className="edu-button" aria-pressed={roster?.id === course.id}
            aria-label={`Ученики курса «${course.title}»`} onClick={() => setRoster(roster?.id === course.id ? undefined : course)}>Ученики</button>
        </div>;
      })}
      <CursorButtons previous={courseList.previous} next={courseList.next} loading={courseList.loading} />
      {roster && <div>
        <h3>Ученики курса «{roster.title}»</h3>
        {rosterList.loading && <Loading />}
        {rosterList.data?.items.length === 0 && <p className="edu-muted">В курсе пока нет учеников.</p>}
        <div className="edu-choice-list">{rosterList.data?.items.map(student => {
          const checked = students.some(row => row.id === student.studentId);
          return <label key={student.studentId}><input type="checkbox" checked={checked}
            disabled={!checked && (student.blocked || students.length >= 500)}
            onChange={() => updateStudents({ id: student.studentId, label: student.displayName })} />
            {student.displayName}{student.blocked && ' · аккаунт заблокирован'}</label>;
        })}</div>
        <CursorButtons previous={rosterList.previous} next={rosterList.next} loading={rosterList.loading} />
      </div>}
      <button type="button" className="edu-button" disabled={!courses.length && !students.length}
        onClick={checkSelection}>Проверить получателей</button>
    </fieldset>
    {preview && <div className="edu-form-stack">
      <p role="status">Найдено получателей: {preview.recipientCount}. Можно выдать: {preview.eligibleCount}.</p>
      {(preview.invalidCourseIds.length > 0 || preview.ineligibleStudentIds.length > 0) &&
        <Feedback message="Список получателей изменился. Уберите недоступные курсы или перепроверьте состав курса." />}
      {!!preview.blockedStudents.length && <label className="edu-inline">
        <input type="checkbox" checked={skipBlocked} onChange={event => setSkipBlocked(event.target.checked)} />
        Пропустить заблокированных: {preview.blockedStudents.map(row => row.displayName).join(', ')}
      </label>}
      {!!preview.alreadyAssignedStudents.length && <label className="edu-inline">
        <input type="checkbox" checked={skipAssigned} onChange={event => setSkipAssigned(event.target.checked)} />
        Пропустить тех, кому уже выдана эта домашка: {preview.alreadyAssignedStudents.map(row => row.displayName).join(', ')}
      </label>}
    </div>}
    <Feedback message={publish.error || check.error} />
    <Actions><button type="submit" className="edu-primary" disabled={busy || !canPublish}>
      {publish.busy ? 'Выдаём…' : 'Опубликовать'}
    </button></Actions>
  </form>;
}

function toggle(rows: Choice[], choice: Choice) {
  return rows.some(row => row.id === choice.id) ? rows.filter(row => row.id !== choice.id) : [...rows, choice];
}

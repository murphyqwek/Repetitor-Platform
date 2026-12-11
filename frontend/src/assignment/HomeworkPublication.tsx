'use client';

import { useRef, useState, type FormEvent } from 'react';
import { type Course, type Page, request, type Student, useAction, useCursorPage } from '../education/client';
import { Actions, CursorButtons, Feedback, Field, Loading } from '../education/controls';
import { assignment, formString, type Structure, type StructureScale, useAssignment } from './client';
import type { Draft } from './Homework';

type Choice = { id: string; label: string };
type CourseChoice = Choice & { students?: Choice[] };
type Recipient = { studentId: string; displayName: string };
type Preview = {
  recipientCount: number; eligibleCount: number; blockedStudents: Recipient[]; alreadyAssignedStudents: Recipient[];
  invalidCourseIds: string[]; ineligibleStudentIds: string[];
};
type Receipt = { id: string; recipientCount: number };

export function HomeworkPublication({ draft, published }: { draft: Draft; published: (receipt: Receipt) => void }) {
  const [courses, setCourses] = useState<CourseChoice[]>([]);
  const [roster, setRoster] = useState<Course>();
  const [preview, setPreview] = useState<Preview>();
  const [skipBlocked, setSkipBlocked] = useState(false);
  const [skipAssigned, setSkipAssigned] = useState(false);
  const [mode, setMode] = useState(draft.examStructureVersionId || draft.durationMinutes ? 'EXAM' : 'HOMEWORK');
  const [date, setDate] = useState('');
  const [scale, setScale] = useState('');
  const structurePath = draft.examDefinitionId && draft.examStructureVersionId
    ? `/exams/${draft.examDefinitionId}/structures/${draft.examStructureVersionId}` : null;
  const structure = useAssignment<Structure>(structurePath);
  const scales = useAssignment<StructureScale[]>(structurePath ? structurePath + '/scales' : null);
  const courseList = useCursorPage<Course>('/courses?scope=OWNED');
  const rosterList = useCursorPage<Student>(roster ? `/courses/${roster.id}/students` : null);
  const updateRoster = useAction();
  const publish = useAction();
  const keys = useRef(new Map<string, string>());
  const selection = {
    courseIds: courses.filter(course => !course.students).map(course => course.id).sort(),
    studentIds: [...new Set(courses.flatMap(course => course.students?.map(student => student.id) ?? []))].sort(),
  };
  const busy = publish.busy || updateRoster.busy;
  const selectedScale = scale || scales.data?.[0]?.id;
  const canPublish = draft.publishable && (!structurePath || !!selectedScale) &&
    courses.length > 0 && selection.studentIds.length <= 500 && (!preview || (
      preview.eligibleCount > 0 && !preview.invalidCourseIds.length && !preview.ineligibleStudentIds.length &&
      (!preview.blockedStudents.length || skipBlocked) && (!preview.alreadyAssignedStudents.length || skipAssigned)));
  const path = '/assignment-templates/' + draft.id;

  function invalidate() { setPreview(undefined); setSkipBlocked(false); setSkipAssigned(false); }
  function chooseCourse(course: Choice, checked: boolean) {
    setCourses(current => [...current.filter(row => row.id !== course.id), ...(checked ? [course] : [])]);
    invalidate();
  }
  function chooseStudent(course: Course, student: Student, checked: boolean) {
    const choice = courses.find(row => row.id === course.id);
    if (checked) {
      const selected = { id: student.studentId, label: student.displayName };
      setCourses(current => [...current.filter(row => row.id !== course.id),
        { id: course.id, label: course.title, students: [...(choice?.students ?? []), selected] }]);
      invalidate();
      return;
    }

    void updateRoster.run(async () => {
      // Remove the recipient from every selected course, including courses with overlapping enrolments.
      const updated = await Promise.all(courses.map(async row => {
        const members = row.students ?? (row.id === course.id && rosterList.data && !rosterList.previous && !rosterList.next
          ? rosterList.data.items.map(member => ({ id: member.studentId, label: member.displayName })) : await courseMembers(row.id));
        if (row.id !== course.id && !members.some(member => member.id === student.studentId)) return row;
        const students = members.filter(member => member.id !== student.studentId);
        return { ...row, students };
      }));
      setCourses(updated.filter(row => row.students?.length !== 0));
      invalidate();
    });
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canPublish || busy) return;
    const form = new FormData(event.currentTarget);
    const [day, month, year] = date.split('.');
    const time = formString(form, 'dueTime');
    const dueAt = new Date(`${year}-${month}-${day}T${time}`);
    const duration = formString(form, 'duration');
    void publish.run(async () => {
      if (!Number.isFinite(dueAt.getTime()) || dueAt.getFullYear() !== Number(year) ||
        dueAt.getMonth() + 1 !== Number(month) || dueAt.getDate() !== Number(day) ||
        `${String(dueAt.getHours()).padStart(2, '0')}:${String(dueAt.getMinutes()).padStart(2, '0')}` !== time) {
        throw new Error('Укажите корректные дату и время сдачи.');
      }
      if (dueAt.getTime() <= Date.now()) throw new Error('Укажите срок сдачи в будущем.');
      const current = await assignment<Preview>(path + '/publication-preview', 'POST', selection);
      setPreview(current);
      if (current.invalidCourseIds.length || current.ineligibleStudentIds.length ||
        (current.blockedStudents.length && !skipBlocked) || (current.alreadyAssignedStudents.length && !skipAssigned)) return;
      if (!current.eligibleCount) throw new Error('Выберите хотя бы одного доступного ученика.');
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

  const rosterChoice = roster && courses.find(course => course.id === roster.id);
  return <form className="edu-form-stack" onSubmit={submit}>
    <h2>{structurePath || draft.durationMinutes ? 'Выдать экзамен' : 'Выдать домашку'}</h2>
    <div className="edu-fields-grid">
      <Field label="Название"><input name="title" defaultValue={draft.title} maxLength={255} required /></Field>
      <div className="edu-fields-grid">
        <Field label="Дата сдачи"><input name="dueDate" inputMode="numeric" placeholder="ДД.ММ.ГГГГ"
          pattern="[0-9]{2}[.][0-9]{2}[.][0-9]{4}" maxLength={10} value={date}
          onChange={event => {
            const digits = event.target.value.replace(/\D/g, '').slice(0, 8);
            setDate([digits.slice(0, 2), digits.slice(2, 4), digits.slice(4)].filter(Boolean).join('.'));
          }} required /></Field>
        <Field label="Время сдачи (местное)"><input name="dueTime" type="time" required /></Field>
      </div>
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
      {scales.data?.length === 0 && <p className="edu-muted">Для этой версии структуры пока нет шкалы. Её можно добавить в каталоге экзаменов.</p>}
      <Feedback message={structure.error || scales.error} />
    </>}
    {draft.durationMinutes && <Field label="Длительность экзамена, мин."><input name="duration" type="number" min={1} max={1440}
      defaultValue={draft.durationMinutes} required /></Field>}
    {mode === 'EXAM' && <p className="edu-muted">Таймер начнётся после старта. Общий дедлайн может сократить время попытки.</p>}
    <Field label="Комментарий ученикам"><textarea name="comment" rows={2} maxLength={4000} /></Field>
    <fieldset className="edu-form-stack" disabled={busy}>
      <legend>Получатели</legend>
      <p className="edu-muted">Выберите целые курсы или откройте список учеников курса для индивидуальной выдачи.</p>
      <div className="edu-inline">{courses.map(course => <button key={course.id} type="button" className="edu-button"
        onClick={() => chooseCourse(course, false)} aria-label={`Убрать курс «${course.label}»`}>
        {course.label}{course.students && ` · ${course.students.length}`} ×</button>)}</div>
      <Feedback message={courseList.error || rosterList.error || updateRoster.error} />
      {selection.studentIds.length > 500 && <Feedback message="Можно выдать домашку максимум 500 ученикам." />}
      {courseList.loading && <Loading />}
      {courseList.data?.items.length === 0 && <p className="edu-muted">У вас пока нет курсов.</p>}
      {courseList.data?.items.map(course => {
        const choice = courses.find(row => row.id === course.id);
        const checked = !!choice && !choice.students;
        return <div key={course.id} className="edu-row">
          <label className="edu-inline edu-grow"><input type="checkbox" checked={checked}
            ref={input => { if (input) input.indeterminate = !!choice?.students; }}
            disabled={!checked && selection.courseIds.length >= 20}
            onChange={event => chooseCourse({ id: course.id, label: course.title }, event.target.checked)} />{course.title}</label>
          <button type="button" className="edu-button" aria-pressed={roster?.id === course.id}
            aria-label={`Ученики курса «${course.title}»`} onClick={() => setRoster(roster?.id === course.id ? undefined : course)}>Ученики</button>
        </div>;
      })}
      <CursorButtons previous={courseList.previous} next={courseList.next} loading={courseList.loading} />
      {roster && <div>
        <h3>Ученики курса «{roster.title}»</h3>
        {(rosterList.loading || updateRoster.busy) && <Loading />}
        {rosterList.data?.items.length === 0 && <p className="edu-muted">В курсе пока нет учеников.</p>}
        <div className="edu-choice-list">{rosterList.data?.items.map(student => {
          const checked = !!rosterChoice && (!rosterChoice.students || rosterChoice.students.some(row => row.id === student.studentId));
          return <label key={student.studentId}><input type="checkbox" checked={checked}
            disabled={!checked && (student.blocked || (selection.studentIds.length >= 500 && !selection.studentIds.includes(student.studentId)))}
            onChange={event => chooseStudent(roster, student, event.target.checked)} />
            {student.displayName}{student.blocked && ' · аккаунт заблокирован'}</label>;
        })}</div>
        <CursorButtons previous={rosterList.previous} next={rosterList.next} loading={rosterList.loading} />
      </div>}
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
    <Feedback message={publish.error} />
    <Actions><button type="submit" className="edu-primary" disabled={busy || !canPublish}>
      {publish.busy ? 'Выдаём…' : 'Опубликовать'}
    </button></Actions>
  </form>;
}

async function courseMembers(id: string) {
  const students: Choice[] = [];
  let cursor: string | null = null;
  do {
    const page: Page<Student> = await request(`/courses/${id}/students?limit=100${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`);
    students.push(...page.items.map(member => ({ id: member.studentId, label: member.displayName })));
    cursor = page.nextCursor;
  } while (cursor);
  return students;
}

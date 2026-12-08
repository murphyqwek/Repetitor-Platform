'use client';

import { useState } from 'react';
import { ArrowLeft, Plus } from 'lucide-react';
import type { Profile } from '../api';
import { useAction } from '../education/client';
import { Actions, Feedback, Loading, Modal } from '../education/controls';
import { assignment, type Subject, type TaskImage, useAssignment } from './client';
import { CursorList } from './controls';
import { HomeworkEditor } from './HomeworkEditor';
import { HomeworkPublication } from './HomeworkPublication';
import { TaskText } from './TaskEditor';
import { StudentHomework } from './StudentHomework';
import { ReviewHomework } from './ReviewHomework';
import { homeworkDate as deadline, statusNames, type ReviewRow, type StudentWork } from './submissionClient';

export type DraftItem = {
  id: string; taskId: string; taskVersionId: string; position: number; maxScore: number; statement: string;
  examPositionId?: string | null; taskDeleted?: boolean; newerVersionAvailable?: boolean;
};
export type Draft = {
  id: string; teacherId: string; title: string; description: string | null; subjectId: number;
  revision: number; taskCount: number; maxScore: number; publishable: boolean; items: DraftItem[] | null;
  examStructureVersionId?: string | null; examDefinitionId?: string | null;
};
type Published = {
  id: string; title: string; comment: string | null; dueAt: string; publishedAt: string; taskCount: number;
  mode?: 'HOMEWORK' | 'EXAM'; durationMinutes?: number | null;
  maxScore: number; recipientCount: number; courses: { id: string; title: string }[] | null; items: DraftItem[] | null;
};
type Section = 'drafts' | 'published' | 'student' | 'reviews';
type Screen = { kind: 'new'; exam?: boolean } | { kind: 'draft' | 'edit' | 'publish' | 'published' | 'student'; id: string }
  | { kind: 'review'; id: string; assignment?: string };

export function Homework({ user }: { user: Profile }) {
  const teacher = user.roles.includes('TEACHER');
  const manage = teacher || user.roles.includes('ADMIN');
  const student = user.roles.includes('STUDENT');
  const [section, setSection] = useState<Section>(manage ? 'drafts' : 'student');
  const [screen, setScreen] = useState<Screen>();
  const [notice, setNotice] = useState('');
  const [revision, setRevision] = useState(0);
  const subjects = useAssignment<Subject[]>(screen?.kind === 'new' || screen?.kind === 'edit' ? '/subjects' : null);
  const draft = useAssignment<Draft>(screen?.kind === 'draft' || screen?.kind === 'edit' || screen?.kind === 'publish'
    ? '/assignment-templates/' + screen.id : null);
  const published = useAssignment<Published>(screen?.kind === 'published' ? '/assignments/' + screen.id : null);
  const [queue, setQueue] = useState(true);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const remove = useAction();
  const current = draft.data;
  const canEdit = current && (current.teacherId === user.id || user.roles.includes('ADMIN'));
  const canPublish = current && teacher && current.teacherId === user.id && current.publishable;

  function choose(next: Section) { setSection(next); setScreen(undefined); setNotice(''); }
  function saved(value: Draft) {
    draft.reload();
    setRevision(value => value + 1);
    setScreen({ kind: 'draft', id: value.id });
  }
  function open(next: Screen) { setNotice(''); setScreen(next); }

  return <section className="edu-panel">
    <nav className="edu-inline" aria-label="Списки домашних заданий">
      {manage && <>
        <button className="edu-button" aria-pressed={section === 'drafts'} onClick={() => choose('drafts')}>Черновики</button>
        <button className="edu-button" aria-pressed={section === 'published'} onClick={() => choose('published')}>Выданные</button>
        <button className="edu-button" aria-pressed={section === 'reviews'} onClick={() => choose('reviews')}>Проверка</button>
      </>}
      {student && <button className="edu-button" aria-pressed={section === 'student'} onClick={() => choose('student')}>Мне выданы</button>}
    </nav>
    {notice && <p className="edu-success" role="status">{notice}</p>}
    {!screen && section === 'drafts' && <>
      {teacher && <div className="edu-section-bar"><h2>Черновики</h2>
        <div className="edu-inline">
          <button className="edu-primary" onClick={() => open({ kind: 'new' })}><Plus />Новая домашка</button>
          <button className="edu-button" onClick={() => open({ kind: 'new', exam: true })}><Plus />Новый пробник</button>
        </div>
      </div>}
      <CursorList<Draft> key={revision} path="/assignment-templates" empty="Черновиков пока нет.">{rows => rows.map(row =>
        <WorkRow key={row.id} title={row.title} info={`${row.examStructureVersionId ? 'Экзаменационный вариант · ' : ''}${workSize(row)}`}
          open={() => open({ kind: 'draft', id: row.id })} />)}
      </CursorList>
    </>}
    {!screen && section === 'published' && <CursorList<Published> path="/assignments" empty="Выданных домашних заданий пока нет.">{rows =>
      rows.map(row => <WorkRow key={row.id} title={row.title}
        info={`${row.mode === 'EXAM' ? 'Пробный экзамен · ' : ''}Срок до ${deadline(row.dueAt)} · Получателей: ${row.recipientCount}`}
        open={() => open({ kind: 'published', id: row.id })} />)}
    </CursorList>}
    {!screen && section === 'student' && <CursorList<StudentWork> path="/submissions/my" empty="Вам пока не выдали домашних заданий.">{rows =>
      rows.map(row => <WorkRow key={row.id} title={row.title}
        info={`${row.mode === 'EXAM' ? 'Пробный экзамен · ' : ''}${row.teacher.displayName} · Срок до ${deadline(row.dueAt)} · ${statusNames[row.status]}`}
        open={() => open({ kind: 'student', id: row.id })} />)}
    </CursorList>}
    {!screen && section === 'reviews' && <>
      <div className="edu-inline" aria-label="Фильтр работ на проверке">
        <button type="button" className="edu-button" aria-pressed={queue} onClick={() => setQueue(true)}>Ждут проверки</button>
        <button type="button" className="edu-button" aria-pressed={!queue} onClick={() => setQueue(false)}>Все сданные</button>
      </div>
      <ReviewList path={queue ? '/submissions/review-queue' : '/submissions'} open={id => open({ kind: 'review', id })} />
    </>}
    {screen && <button className="edu-back" onClick={() => {
      if (screen.kind === 'edit' || screen.kind === 'publish') setScreen({ kind: 'draft', id: screen.id });
      else if (screen.kind === 'review' && screen.assignment) setScreen({ kind: 'published', id: screen.assignment });
      else setScreen(undefined);
    }}><ArrowLeft />Назад</button>}
    <Feedback message={draft.error || published.error || subjects.error} />
    {(draft.loading || published.loading || subjects.loading) && <Loading />}
    {subjects.data && (screen?.kind === 'new' || (screen?.kind === 'edit' && current)) &&
      <HomeworkEditor key={current ? `${current.id}:${current.revision}` : 'new'} draft={current} subjects={subjects.data}
        exam={screen.kind === 'new' ? !!screen.exam : !!current?.examStructureVersionId}
        bankOwner={current && (!teacher || current.teacherId !== user.id) ? current.teacherId : undefined} saved={saved} />}
    {screen?.kind === 'draft' && current && <>
      <div className="edu-section-bar"><h2>{current.title}</h2><span className="edu-muted">{workSize(current)}</span></div>
      {current.description && <p>{current.description}</p>}
      <WorkItems items={current.items} />
      {canEdit && <Actions>
        <button className="edu-button" onClick={() => open({ kind: 'edit', id: current.id })}>Редактировать</button>
        <button className="edu-button edu-danger-text" onClick={() => setConfirmDelete(true)}>Удалить черновик</button>
        {canPublish && <button className="edu-primary" onClick={() => open({ kind: 'publish', id: current.id })}>
          {current.examStructureVersionId ? 'Выдать вариант' : 'Выдать домашку'}
        </button>}
      </Actions>}
      {current.examStructureVersionId && !current.publishable &&
        <p className="edu-muted">Заполните все позиции структуры, чтобы выдать вариант.</p>}
      {confirmDelete && <Modal title="Удалить черновик?" close={() => setConfirmDelete(false)}>
        <p>{current.title}</p>
        <Feedback message={remove.error} />
        <Actions><button className="edu-button" onClick={() => setConfirmDelete(false)}>Отмена</button>
          <button className="edu-destructive" disabled={remove.busy} onClick={() => void remove.run(async () => {
            await assignment('/assignment-templates/' + current.id, 'DELETE');
            setConfirmDelete(false); setScreen(undefined);
          })}>Удалить</button></Actions>
      </Modal>}
    </>}
    {screen?.kind === 'publish' && current && <HomeworkPublication draft={current} published={receipt => {
      choose('published');
      setScreen({ kind: 'published', id: receipt.id });
      setNotice(`Домашка выдана. Получателей: ${receipt.recipientCount}.`);
    }} />}
    {published.data && <>
      <div className="edu-section-bar"><h2>{published.data.title}</h2><span className="edu-muted">{workSize(published.data)}</span></div>
      <p>Срок до {deadline(published.data.dueAt)} · Получателей: {published.data.recipientCount}</p>
      {published.data.mode === 'EXAM' && <p>Пробный экзамен · {published.data.durationMinutes} мин. с начала попытки</p>}
      {!!published.data.courses?.length && <p>Курсы: {published.data.courses.map(course => course.title).join(', ')}</p>}
      {published.data.comment && <p>{published.data.comment}</p>}
      <h3>Сданные работы</h3>
      <ReviewList path={`/assignments/${published.data.id}/submissions`}
        open={id => open({ kind: 'review', id, assignment: published.data?.id })} />
      <WorkItems items={published.data.items} />
    </>}
    {screen?.kind === 'student' && <StudentHomework id={screen.id} />}
    {screen?.kind === 'review' && <ReviewHomework id={screen.id} />}
  </section>;
}

function ReviewList({ path, open }: { path: string; open: (id: string) => void }) {
  return <CursorList<ReviewRow> key={path} path={path} empty="Сданных работ пока нет.">{rows => rows.map(row =>
    <WorkRow key={row.id} title={`${row.student.displayName || 'Ученик'} · ${row.title}`}
      info={`${statusNames[row.status]} · Сдано ${deadline(row.submittedAt)}${row.finalScore == null ? '' : ` · ${row.finalScore}/${row.maxScore}`}`}
      open={() => open(row.id)} />)}
  </CursorList>;
}

function WorkRow({ title, info, open }: { title: string; info: string; open: () => void }) {
  return <div className="edu-row"><div className="edu-grow"><strong>{title}</strong><small>{info}</small></div>
    <button className="edu-button" onClick={open} aria-label={`Открыть «${title}»`}>Открыть</button></div>;
}

function workSize(row: { taskCount: number; maxScore: number }) {
  return `Задач: ${row.taskCount} · Баллы: ${row.maxScore}`;
}

function WorkItems({ items }: { items: (Pick<DraftItem, 'id' | 'position' | 'maxScore' | 'statement' | 'taskDeleted' | 'newerVersionAvailable'>
  & { images?: TaskImage[] })[] | null }) {
  return <>{items?.map(item => <article className="edu-panel" key={item.id}>
    <h3>Задача {item.position} · Баллы: {item.maxScore}</h3>
    {item.taskDeleted && <p className="edu-muted">Задача удалена из банка.</p>}
    {!item.taskDeleted && item.newerVersionAvailable && <p className="edu-muted">В банке есть новая версия.</p>}
    <TaskText text={item.statement} images={item.images} />
  </article>)}</>;
}

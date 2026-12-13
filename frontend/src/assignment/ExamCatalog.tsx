'use client';

import { useState, type FormEvent } from 'react';
import { Plus } from 'lucide-react';
import { useAction } from '../education/client';
import { Feedback, Field, Modal } from '../education/controls';
import { assignment, formString, type Subject, type Task, type TaskDetail, type Topic, withQuery } from './client';
import { CursorList } from './controls';
import { TaskText } from './TaskEditor';

export function ExamCatalog({ admin, subject, newExam, openTopic }: {
  admin: boolean; subject?: Subject; newExam: () => void; openTopic: (topic: Topic) => void;
}) {
  const [section, setSection] = useState<'exams' | 'topics'>('exams');
  return <>
    <nav className="edu-tabs" aria-label="Справочники">
      <button aria-pressed={section === 'exams'} onClick={() => setSection('exams')}>Экзамены</button>
      <button aria-pressed={section === 'topics'} onClick={() => setSection('topics')}>Темы</button>
    </nav>
    {section === 'exams' && <section className="edu-panel">
      <button className="edu-primary" onClick={newExam}><Plus />Новый экзамен</button>
    </section>}
    {section === 'topics' && <Topics subject={subject} admin={admin} openTopic={openTopic} />}
  </>;
}

function Topics({ subject, admin, openTopic }: { subject?: Subject; admin: boolean; openTopic: (topic: Topic) => void }) {
  const [filter, setFilter] = useState({ search: '', active: '' });
  const [edit, setEdit] = useState<Topic | 'create'>();
  const [fill, setFill] = useState<Topic>();
  const [revision, setRevision] = useState(0);
  const path = withQuery('/topics', filter);
  return <section className="edu-panel">
    <div className="edu-section-bar"><h2>Темы</h2>
      {admin && <button className="edu-primary" disabled={!subject} onClick={() => setEdit('create')}><Plus />Новая тема</button>}</div>
    <form className="edu-form-bar" onSubmit={event => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      setFilter({ search: formString(form, 'search'), active: formString(form, 'active') });
    }}>
      <Field label="Название"><input name="search" maxLength={200} /></Field>
      <Field label="Статус"><select name="active"><option value="">Все</option><option value="true">Активные</option><option value="false">Неактивные</option></select></Field>
      <button className="edu-button">Найти</button>
    </form>
    <CursorList<Topic> key={`${path}:${revision}`} path={path} empty="Темы не найдены.">{items => items.map(item => <div key={item.id} className="edu-row">
      <div className="edu-grow"><strong>{item.name}</strong>{!item.isActive && <small>Неактивна</small>}</div>
      <button className="edu-button" onClick={() => openTopic(item)}>Задания темы</button>
      {admin && item.isActive && <button className="edu-button" onClick={() => setFill(item)}>Добавить задания</button>}
      {admin && <button className="edu-button" onClick={() => setEdit(item)}>Редактировать</button>}
    </div>)}</CursorList>
    {edit && subject && <TopicForm topic={edit === 'create' ? undefined : edit} subjectId={subject.id} close={() => setEdit(undefined)} saved={() => {
      setEdit(undefined); setRevision(value => value + 1);
    }} />}
    {fill && <TopicTasks topic={fill} close={() => setFill(undefined)} />}
  </section>;
}

function TopicTasks({ topic, close }: { topic: Topic; close: () => void }) {
  const [search, setSearch] = useState('');
  const [linked, setLinked] = useState<string[]>([]);
  const save = useAction();
  const path = withQuery('/tasks', { scope: 'IMPORTED', subjectId: topic.subjectId, search: search.trim(), limit: 10 });
  async function add(id: string) {
    const url = '/tasks/' + id;
    const task = await assignment<TaskDetail>(url);
    if (!task.topics.some(current => current.id === topic.id)) {
      await assignment(url, 'PUT', {
        subjectId: task.subjectId, statement: task.statement, explanation: task.explanation,
        answerType: task.answerType, answerConfig: task.answerConfig, correctAnswer: task.correctAnswer, maxScore: task.maxScore,
        examPositionIds: task.examPositions.map(position => position.id),
        topicIds: [...task.topics.map(current => current.id), topic.id], expectedVersionId: task.versionId,
      });
    }
    setLinked(ids => [...ids, id]);
  }
  return <Modal title={`Добавить в тему «${topic.name}»`} close={close} wide>
    <Field label="Поиск по импортированным заданиям"><input value={search} onChange={event => setSearch(event.target.value)} maxLength={1000} /></Field>
    <Feedback message={save.error} />
    <CursorList<Task> key={path} path={path} empty="Задания не найдены.">{items => items.map(task => {
      const added = task.topics.some(current => current.id === topic.id) || linked.includes(task.id);
      return <div key={task.id} className="edu-row">
        <div className="edu-task-preview edu-grow"><TaskText text={task.statement} taskVersion={task} /></div>
        <button type="button" className="edu-button" disabled={added || save.busy} onClick={() => void save.run(() => add(task.id))}>
          {added ? 'В теме' : 'Добавить'}
        </button>
      </div>;
    })}</CursorList>
  </Modal>;
}

function TopicForm({ topic, subjectId, close, saved }: { topic?: Topic; subjectId: number; close: () => void; saved: () => void }) {
  const action = useAction(saved);
  const [confirm, setConfirm] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = formString(form, 'name');
    void action.run(() => topic ? assignment(`/topics/${topic.id}`, 'PATCH', { name, isActive: form.get('active') === 'on' })
      : assignment('/topics', 'POST', { name, subjectId }));
  }
  return <Modal title={topic ? 'Редактировать тему' : 'Новая тема'} close={close}><form className="edu-form-stack" onSubmit={submit}>
    <Field label="Название темы"><input name="name" required maxLength={200} defaultValue={topic?.name} /></Field>
    {topic && <label className="edu-inline"><input type="checkbox" name="active" defaultChecked={topic.isActive} />Активна</label>}
    <Feedback message={action.error} />
    <div className="edu-inline"><button className="edu-primary" disabled={action.busy}>Сохранить</button>
      {topic?.isActive && <button type="button" className={confirm ? 'edu-destructive' : 'edu-button'} disabled={action.busy} onClick={() => {
        if (confirm) void action.run(() => assignment(`/topics/${topic.id}`, 'DELETE'));
        else setConfirm(true);
      }}>{confirm ? 'Подтвердить деактивацию' : 'Деактивировать'}</button>}</div>
  </form></Modal>;
}

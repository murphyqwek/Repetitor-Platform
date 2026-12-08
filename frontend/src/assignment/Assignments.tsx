'use client';

import { useState, type FormEvent } from 'react';
import { ArrowLeft, Plus } from 'lucide-react';
import type { Profile } from '../api';
import { Actions, Feedback, Field, Loading, Modal } from '../education/controls';
import { useAction } from '../education/client';
import { answerNames, assignment, assignmentLink, formString, taskSourceNames, type Receipt, type Structure, type Subject,
  type Task, type TaskDetail, type TaskVersion, useAssignment, withQuery } from './client';
import { CursorList, ExamPicker, StructurePicker, TopicPicker } from './controls';
import { TaskEditor, TaskText } from './TaskEditor';
import { ExamCatalog } from './ExamCatalog';
import { useTaskActivity } from './StudentActivity';
import { TaskImports } from './TaskImports';
import { TaskPractice } from './TaskPractice';
import { Homework } from './Homework';

type Filters = Record<string, string | number | undefined>;
type Variant = { key: string; subjectId: number; year: number; number: number; taskCount: number };

export function Assignments({ user }: { user: Profile }) {
  const [section, setSection] = useState<'bank' | 'catalog' | 'imports' | 'homework'>('bank');
  const admin = user.roles.includes('ADMIN');
  const subjects = useAssignment<Subject[]>(section === 'bank' || section === 'catalog' ? '/subjects' : null);
  return <>
    <header className="edu-heading"><h1>Задачи</h1></header>
    <nav className="edu-tabs" aria-label="Разделы задач">
      <button aria-pressed={section === 'bank'} onClick={() => setSection('bank')}>Банк задач</button>
      <button aria-pressed={section === 'homework'} onClick={() => setSection('homework')}>Домашние задания</button>
      <button aria-pressed={section === 'catalog'} onClick={() => setSection('catalog')}>Экзамены и темы</button>
      {admin && <button aria-pressed={section === 'imports'} onClick={() => setSection('imports')}>Импорт</button>}
    </nav>
    {section === 'homework' ? <Homework user={user} /> : section === 'imports' ? admin && <TaskImports /> : <>
      <Feedback message={subjects.error} />
      {subjects.loading && <Loading />}
      {subjects.data && (section === 'bank' ? <TaskBank user={user} subjects={subjects.data} />
        : <ExamCatalog admin={admin} subjects={subjects.data} />)}
    </>}
  </>;
}

function TaskBank({ user, subjects }: { user: Profile; subjects: Subject[] }) {
  const teacher = user.roles.includes('TEACHER');
  const admin = user.roles.includes('ADMIN');
  const [selected, setSelected] = useState<string>();
  const [create, setCreate] = useState(false);
  const [receipt, setReceipt] = useState<Receipt>();
  const [revision, setRevision] = useState(0);
  const [filters, setFilters] = useState<Filters>({ scope: 'AVAILABLE' });
  const path = withQuery('/tasks', filters);
  return <>
    {selected && <TaskView key={selected} id={selected} user={user} subjects={subjects} receipt={receipt} back={() => {
      setSelected(undefined); setReceipt(undefined); setRevision(value => value + 1);
    }} />}
    <section className="edu-panel" hidden={!!selected}>
    <div className="edu-section-bar"><h2>Банк задач</h2>
      {teacher && <button className="edu-primary" disabled={!subjects.length} onClick={() => setCreate(true)}><Plus />Новая задача</button>}</div>
    <TaskFilters teacher={teacher} admin={admin} subjects={subjects} applied={filters} apply={setFilters} />
    <CursorList<Task> key={`${path}:${revision}`} path={path} empty="Задачи не найдены.">{items => {
      const byNumber = (task: Task) => Number(task.source?.externalKey.split(':').at(-1) || 0);
      const ordered = filters.variant ? [...items].sort((a, b) => byNumber(a) - byNumber(b)) : items;
      return ordered.map(task => <div key={task.id} className="edu-row">
      <div className="edu-grow"><div className="edu-task-preview"><TaskText text={task.statement} /></div>
        <small>{subjects.find(subject => subject.id === task.subjectId)?.name} · {answerNames[task.answerType]} · {task.maxScore} баллов
          {task.source && ` · ${taskSourceNames[task.source.code] ?? task.source.code}`}</small></div>
      <button className="edu-button" onClick={() => setSelected(task.id)}>Открыть</button>
    </div>);
    }}</CursorList>
    {create && <TaskEditor subjects={subjects} close={() => setCreate(false)} saved={result => {
      setReceipt(result); setCreate(false); setSelected(result.id);
    }} />}
    </section>
  </>;
}

function TaskFilters({ teacher, admin, subjects, applied, apply }: {
  teacher: boolean; admin: boolean; subjects: Subject[]; applied: Filters; apply: (filters: Filters) => void;
}) {
  const [subject, setSubject] = useState(Number(applied.subjectId || 0));
  const [variant, setVariant] = useState(String(applied.variant || ''));
  const variants = useAssignment<Variant[]>('/tasks/variants');
  const [scope, setScope] = useState(String(applied.scope || 'AVAILABLE'));
  const [topics, setTopics] = useState<Subject[]>([]);
  const [exam, setExam] = useState(String(applied.examDefinitionId || ''));
  const [structure, setStructure] = useState<Structure>();
  const [advanced, setAdvanced] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    apply({ scope, search: formString(form, 'search'), subjectId: subject || undefined,
      answerType: formString(form, 'answerType'), checkMode: formString(form, 'checkMode'), teacherId: formString(form, 'teacherId'),
      examDefinitionId: exam, examStructureVersionId: structure?.id,
      position: formString(form, 'position'), topicIds: topics.map(topic => topic.id).join(','), variant,
    });
  }
  return <form className="edu-form-stack" onSubmit={submit}>
    <div className="edu-fields-grid">
      <Field label="Область поиска"><select value={scope} onChange={event => {
        const next = event.target.value;
        setScope(next);
        if (next === 'OWNED' && !teacher) setAdvanced(true);
      }}>
        <option value="AVAILABLE">Доступные</option><option value="IMPORTED">Импортированные</option>
        {(teacher || admin) && <option value="OWNED">{teacher ? 'Свои задачи' : 'Задачи преподавателя'}</option>}
        {admin && <option value="ALL">Все задачи</option>}
      </select></Field>
      <Field label="Предмет"><select value={subject} onChange={event => {
        setSubject(Number(event.target.value)); setTopics([]); setExam(''); setStructure(undefined); setVariant('');
      }}><option value={0}>Все предметы</option>{subjects.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></Field>
      {!!variants.data?.length && <Field label="Вариант"><select value={variant} onChange={event => setVariant(event.target.value)}>
        <option value="">Все варианты</option>
        {variants.data.filter(item => !subject || item.subjectId === subject).map(item =>
          <option key={item.key} value={item.key}>Ларин · ЕГЭ {item.year} · №{item.number} ({item.taskCount})</option>)}
      </select></Field>}
      <Field label="Поиск по условию"><input name="search" defaultValue={applied.search} maxLength={1000} /></Field>
      <Field label="Тип ответа"><select name="answerType" defaultValue={applied.answerType || ''}>
        <option value="">Любой</option>{Object.entries(answerNames).map(([id, name]) => <option key={id} value={id}>{name}</option>)}
      </select></Field>
    </div>
    <details className="edu-disclosure" open={advanced} onToggle={event => setAdvanced(event.currentTarget.open)}>
      <summary>Дополнительные фильтры</summary>
      <div className="edu-fields-grid">
        <Field label="Проверка"><select name="checkMode" defaultValue={applied.checkMode || ''}>
          <option value="">Любая</option><option value="AUTOMATIC">Автоматическая</option><option value="MANUAL">Ручная</option></select></Field>
        <Field label="Номер позиции"><input name="position" type="number" min={1} defaultValue={applied.position} /></Field>
        {admin && <Field label="ID преподавателя"><input name="teacherId" defaultValue={applied.teacherId}
          required={scope === 'OWNED' && !teacher} pattern="[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}" /></Field>}
      </div>
      <TopicPicker key={subject} subjectId={subject} selected={topics} maximum={20} change={setTopics} />
      {advanced && <><ExamPicker key={subject} subjectId={subject || undefined} examId={exam} choose={id => { setExam(id); setStructure(undefined); }} />
        {exam && <StructurePicker examId={exam} selected={structure?.id} choose={setStructure} />}
        {exam && <button type="button" className="edu-button" onClick={() => { setExam(''); setStructure(undefined); }}>Снять фильтр по экзамену</button>}</>}
    </details>
    <div><button className="edu-button">Найти задачи</button></div>
  </form>;
}

function TaskView({ id, user, subjects, receipt: initial, back }: {
  id: string; user: Profile; subjects: Subject[]; receipt?: Receipt; back: () => void;
}) {
  const root = `/tasks/${id}`;
  const teacher = user.roles.includes('TEACHER');
  const admin = user.roles.includes('ADMIN');
  const student = user.roles.includes('STUDENT');
  const [receipt, setReceipt] = useState(initial);
  const [version, setVersion] = useState('');
  const [showHistory, setShowHistory] = useState(false);
  const [edit, setEdit] = useState(false);
  const [remove, setRemove] = useState(false);
  const [notice, setNotice] = useState('');
  const current = useAssignment<TaskDetail>(root);
  const historical = useAssignment<TaskDetail>(version ? `${root}/versions/${version}` : null);
  const task = version ? historical.data : current.data;
  useTaskActivity(user.roles.includes('STUDENT') && !version ? task ?? undefined : undefined);
  const manage = admin || (teacher && current.data?.teacherId === user.id) || (!!receipt && teacher);
  const canReadHistory = manage || (teacher && current.data?.origin === 'IMPORTED');
  const action = useAction();
  const publicationId = task?.versionId || receipt?.versionId;
  const publication = useAssignment<{ publicationState: string; errorCode: string | null }>(
    manage && publicationId ? `${root}/versions/${publicationId}/publication` : null);
  const publicationNames: Record<string, string> = { ACTIVE: 'Опубликована', PENDING: 'Публикуется', FAILED: 'Ошибка публикации' };
  const copy = () => {
    if (!task) return;
    void action.run(async () => {
      const result = await assignment<Receipt>(`${root}/copy`, 'POST', { sourceVersionId: task.versionId });
      setNotice(`Копия создана. Версия ${result.version} доступна в своих задачах.`);
    });
  };
  return <>
    <button className="edu-back" onClick={back}><ArrowLeft />Банк задач</button>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Задача{task && ` · версия ${task.version}`}</h2>
        {task && <div className="edu-inline">
          {teacher && task.origin === 'IMPORTED' && <button className="edu-button" disabled={action.busy} onClick={copy}>Скопировать к себе</button>}
          {manage && !version && <><button className="edu-button" onClick={() => setEdit(true)}>Редактировать</button>
            <button className="edu-button" onClick={() => setRemove(true)}>Удалить</button></>}
        </div>}</div>
      <Feedback message={historical.error || (!receipt || !publication.data ? current.error : undefined) || action.error || publication.error} />
      {notice && <p className="edu-success" role="status">{notice}</p>}
      {(current.loading || historical.loading) && <Loading />}
      {publication.data && <div className="edu-inline">
        <span className="edu-muted">{publicationNames[publication.data.publicationState] ?? publication.data.publicationState}
          {publication.data.errorCode && ` · ${publication.data.errorCode}`}</span>
        {publication.data.publicationState !== 'ACTIVE' && <button className="edu-button" onClick={() => { publication.reload(); current.reload(); }}>Обновить статус</button>}
      </div>}
      {task && <>
        <p className="edu-muted">{subjects.find(subject => subject.id === task.subjectId)?.name} · {answerNames[task.answerType]} · {task.maxScore} баллов</p>
        <TaskText text={task.statement} images={task.images} />
        {!student && task.answerConfig.options && <ol>{task.answerConfig.options.map(option => <li key={option.id}>{option.text}</li>)}</ol>}
        {!student && task.answerConfig.keys && <p>{task.answerConfig.keys.join(' · ')}</p>}
        {student && !version && <TaskPractice key={task.versionId} task={task} />}
        {task.topics.length > 0 && <p><strong>Темы</strong> {task.topics.map(topic => topic.name).join(', ')}</p>}
        {task.examPositions.length > 0 && <p><strong>Позиции экзаменов</strong> {task.examPositions.map(position => position.position).join(', ')}</p>}
        {(teacher || admin) && task.correctAnswer && <AnswerSummary task={task} />}
        {(teacher || admin) && task.explanation && <><h3>Решение</h3><TaskText text={task.explanation} images={task.images} /></>}
        {task.images.length > 0 && <ul className="edu-access-list">{task.images.map(image =>
          <li key={image.id}><a className="text-link" href={assignmentLink(image.downloadUrl)}>{image.fileName}</a></li>)}</ul>}
        {admin && task.origin === 'IMPORTED' && !version && <details className="edu-disclosure"><summary>Настройки импорта</summary>
          <div className="edu-inline">{[true, false].map(manualOverride => <button key={String(manualOverride)} className="edu-button" disabled={action.busy}
            onClick={() => void action.run(async () => {
              await assignment(`${root}/import-settings`, 'PATCH', { manualOverride });
              setNotice(manualOverride ? 'Правки защищены от импорта.' : 'Обновление из источника разрешено.');
            })}>{manualOverride ? 'Защитить правки' : 'Разрешить обновление'}</button>)}</div>
        </details>}
      </>}
    </section>
    {canReadHistory && <section className="edu-panel">
      <button className="edu-button" aria-expanded={showHistory} onClick={() => setShowHistory(value => !value)}>История версий</button>
      {showHistory && <CursorList<TaskVersion> key={current.data?.versionId ?? root} path={`${root}/versions`} empty="Версий пока нет.">{items =>
        <div className="edu-choice-list">{items.map(item => <button key={item.id} className="edu-button"
          aria-pressed={version === item.id || (!version && item.current)} onClick={() => setVersion(item.current ? '' : item.id)}>
          Версия {item.version}{item.current ? ' · текущая' : ''}</button>)}</div>}</CursorList>}
    </section>}
    {edit && task && <TaskEditor subjects={subjects} task={task} close={() => setEdit(false)} saved={result => {
      setReceipt(result); setEdit(false); current.reload(); publication.reload();
    }} />}
    {remove && <Modal title="Удалить задачу?" close={() => setRemove(false)}>
      <p>Задача исчезнет из банка вместе с доступом к её версиям.</p><Feedback message={action.error} />
      <Actions><button className="edu-destructive" disabled={action.busy} onClick={() => void action.run(async () => {
        await assignment(root, 'DELETE');
        back();
      })}>Удалить</button></Actions>
    </Modal>}
  </>;
}

function AnswerSummary({ task }: { task: TaskDetail }) {
  const answer = task.correctAnswer;
  if (!answer) return null;
  let values: string[];
  if (task.answerType === 'MATCHING') values = Object.entries(answer).map(([key, value]) => `${key} — ${value}`);
  else if (Array.isArray(answer.acceptedAnswers)) values = answer.acceptedAnswers.map(String);
  else {
    const selected = Array.isArray(answer.correctOptionIds) ? answer.correctOptionIds : [answer.correctOptionId];
    values = selected.map(id => task.answerConfig.options?.find(option => option.id === id)?.text || String(id));
  }
  return <p><strong>Правильный ответ</strong> {values.join(' · ')}</p>;
}

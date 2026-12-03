'use client';

import { useState, type ReactNode } from 'react';
import { CursorButtons, Feedback, Field, Loading } from '../education/controls';
import { useCursorPage } from '../education/client';
import { assignmentPath, type Exam, type ExamType, type Structure, type Subject, type Topic, useAssignment, withQuery } from './client';

export function CursorList<T>({ path, empty, children }: { path: string; empty: string; children: (items: T[]) => ReactNode }) {
  const data = useCursorPage<T>(assignmentPath(path));
  return <>
    <Feedback message={data.error} />
    {data.loading && <Loading />}
    {data.data && (data.data.items.length ? children(data.data.items) : <p className="edu-muted">{empty}</p>)}
    <CursorButtons previous={data.previous} next={data.next} loading={data.loading} />
  </>;
}

export function TopicPicker({ subjectId, selected, maximum, change }: {
  subjectId: number; selected: Subject[]; maximum: number; change: (topics: Subject[]) => void;
}) {
  const [name, setName] = useState('');
  const [open, setOpen] = useState(false);
  const path = withQuery('/topics', { subjectId, search: name.trim(), active: true });
  return <details className="edu-disclosure" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>Темы{selected.length > 0 && ` · ${selected.length}`}</summary>
    {selected.length > 0 && <div className="edu-inline edu-selection">{selected.map(topic => <button type="button" className="edu-button"
      key={topic.id} onClick={() => change(selected.filter(item => item.id !== topic.id))} aria-label={`Убрать тему «${topic.name}»`}>{topic.name} ×</button>)}</div>}
    {open && (subjectId ? <TopicOptions path={path} name={name} setName={setName} selected={selected} maximum={maximum} change={change} />
      : <p className="edu-muted">Выберите предмет.</p>)}
  </details>;
}

function TopicOptions({ path, name, setName, selected, maximum, change }: {
  path: string; name: string; setName: (name: string) => void; selected: Subject[];
  maximum: number; change: (topics: Subject[]) => void;
}) {
  return <>
    <Field label="Поиск темы"><input value={name} onChange={event => setName(event.target.value)} maxLength={200} /></Field>
    <CursorList<Topic> key={path} path={path} empty="Нет подходящих тем.">{items => <div className="edu-choice-list">{items.map(topic => {
      const checked = selected.some(item => item.id === topic.id);
      return <label key={topic.id}><input type="checkbox" checked={checked} disabled={!checked && selected.length >= maximum}
        onChange={() => change(checked ? selected.filter(item => item.id !== topic.id) : [...selected, topic])} />{topic.name}</label>;
    })}</div>}</CursorList>
  </>;
}

export function ExamPicker({ subjectId, examId, choose }: { subjectId?: number; examId: string; choose: (value: string) => void }) {
  const types = useAssignment<ExamType[]>(withQuery('/exam-types', { subjectId }));
  const [type, setType] = useState('');
  const [year, setYear] = useState('');
  const path = withQuery('/exams', { examTypeId: type, year });
  return <>
    <div className="edu-fields-grid">
      <Field label="Тип экзамена"><select value={type} onChange={event => setType(event.target.value)}>
        <option value="">Все типы</option>{types.data?.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select></Field>
      <Field label="Год экзамена"><input type="number" min={1} max={32767} value={year} onChange={event => setYear(event.target.value)} /></Field>
    </div>
    <Feedback message={types.error} />
    <CursorList<Exam> key={path} path={path} empty="Экзамены не найдены.">{items => <div className="edu-choice-list">
      {items.filter(exam => !subjectId || types.data?.some(item => item.id === exam.examTypeId)).map(exam => (
        <button type="button" className="edu-button" aria-pressed={examId === exam.id} key={exam.id} onClick={() => choose(exam.id)}>
          {types.data?.find(item => item.id === exam.examTypeId)?.name || 'Экзамен'} · {exam.year}
        </button>
      ))}
    </div>}</CursorList>
  </>;
}

export function StructurePicker({ examId, selected, choose }: { examId: string; selected?: string; choose: (item: Structure) => void }) {
  return <CursorList<Structure> key={examId} path={`/exams/${examId}/structures`} empty="Структур пока нет.">{items => <div className="edu-choice-list">
    {items.map(item => <button type="button" className="edu-button" aria-pressed={selected === item.id} key={item.id}
      onClick={() => choose(item)}>Версия {item.version} · {item.positions.length} заданий · {item.maxScore} баллов</button>)}
  </div>}</CursorList>;
}

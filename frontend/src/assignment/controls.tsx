'use client';

import { useState, type ReactNode } from 'react';
import { CursorButtons, Feedback, Field, Loading } from '../education/controls';
import { useCursorPage } from '../education/client';
import { assignmentPath, type Subject, type Topic, withQuery } from './client';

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

'use client';

import { useState, type FormEvent } from 'react';
import { useAction } from '../education/client';
import { Actions, Feedback, Field } from '../education/controls';
import { assignment, formString, type Structure, type Subject, type Task, useAssignment, withQuery } from './client';
import { CursorList, ExamPicker, StructurePicker } from './controls';
import type { Draft, DraftItem } from './Homework';
import { TaskText } from './TaskEditor';

type ImportVariant = { key: string; year: number; number: number; subjectId: number };

export function HomeworkEditor({ draft, subjects, bankOwner, exam, saved }: {
  draft?: Draft; subjects: Subject[]; bankOwner?: string; exam: boolean; saved: (value: Draft) => void;
}) {
  const [subject, setSubject] = useState(draft?.subjectId ?? subjects[0]?.id ?? 0);
  const [items, setItems] = useState(draft?.items ?? []);
  const [query, setQuery] = useState('');
  const [scope, setScope] = useState(bankOwner ? 'IMPORTED' : 'AVAILABLE');
  const [variant, setVariant] = useState('');
  const [picker, setPicker] = useState(false);
  const [examId, setExamId] = useState(draft?.examDefinitionId ?? '');
  const [picked, setPicked] = useState<Structure>();
  const [position, setPosition] = useState('');
  const originalStructure = useAssignment<Structure>(examId && examId === draft?.examDefinitionId && draft.examStructureVersionId && !picked
    ? `/exams/${examId}/structures/${draft.examStructureVersionId}` : null);
  const layout = picked ?? originalStructure.data;
  const slot = layout?.positions.find(row => row.id === position) ??
    layout?.positions.find(row => !items.some(item => item.examPositionId === row.id)) ?? layout?.positions[0];
  const variants = useAssignment<ImportVariant[]>(picker ? '/tasks/variants' : null);
  const save = useAction();
  const path = withQuery('/tasks', {
    scope, subjectId: subject, search: query.trim(), variant, limit: 10,
    teacherId: scope === 'OWNED' ? bankOwner : undefined,
    examStructureVersionId: layout?.id, position: slot?.position,
  });

  function move(index: number, direction: -1 | 1) {
    const reordered = [...items];
    const to = index + direction;
    [reordered[to], reordered[index]] = [reordered[index], reordered[to]];
    setItems(reordered);
  }
  function add(task: Task, previous?: DraftItem) {
    const item = { id: task.versionId, taskId: task.id, taskVersionId: task.versionId, position: slot?.position ?? 0,
      statement: task.statement, maxScore: slot?.maxScore ?? previous?.maxScore ?? task.maxScore, examPositionId: slot?.id };
    const next = previous ? items.map(row => row.id === previous.id ? item : row) : [...items, item];
    setItems(exam ? next.sort((left, right) => left.position - right.position) : next);
    if (slot) setPosition(layout?.positions.find(row => !next.some(item => item.examPositionId === row.id))?.id ?? slot.id);
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const result = {
      title: formString(form, 'title'), description: formString(form, 'description') || null, subjectId: subject,
      expectedRevision: draft?.revision,
      examStructureVersionId: layout?.id,
      items: items.map((item, index) => ({ taskVersionId: item.taskVersionId, position: exam ? item.position : index + 1,
        maxScore: item.maxScore, examPositionId: item.examPositionId })),
    };
    void save.run(async () => saved(await assignment<Draft>(draft ? '/assignment-templates/' + draft.id : '/assignment-templates',
      draft ? 'PUT' : 'POST', result)));
  }

  return <form className="edu-form-stack" onSubmit={submit}>
    <h2>{draft ? 'Редактировать черновик' : exam ? 'Новый пробник' : 'Новая домашка'}</h2>
    <div className="edu-fields-grid">
      <Field label="Название"><input name="title" defaultValue={draft?.title} maxLength={255} required /></Field>
      <Field label="Предмет"><select value={subject} disabled={items.length > 0} onChange={event => {
        setSubject(Number(event.target.value)); setVariant(''); setExamId(''); setPicked(undefined); setPosition('');
      }} required>
        <option value={0} disabled>Выберите предмет</option>
        {subjects.map(row => <option key={row.id} value={row.id}>{row.name}</option>)}
      </select></Field>
    </div>
    <Field label="Описание черновика"><textarea name="description" rows={2} defaultValue={draft?.description ?? ''} maxLength={4000} /></Field>
    {exam && <>
      <Feedback message={originalStructure.error} />
      {layout && <p>Структура версии {layout.version} · Заполнено {items.length} из {layout.positions.length} позиций</p>}
      {items.length === 0 && <details className="edu-disclosure" open={!layout}>
        <summary>Выбрать экзамен и структуру</summary>
        <ExamPicker subjectId={subject} examId={examId} choose={id => { setExamId(id); setPicked(undefined); setPosition(''); }} />
        {examId && <StructurePicker examId={examId} selected={layout?.id} choose={item => { setPicked(item); setPosition(''); }} />}
      </details>}
    </>}
    <h3>Задачи</h3>
    {items.map((item, index) => <div className="edu-row" key={item.id}>
      <div className="edu-grow">
        <strong>Задача {exam ? item.position : index + 1}{exam && ` · Баллы: ${item.maxScore}`}</strong>
        <div className="edu-task-preview"><TaskText text={item.statement} /></div>
        {item.taskDeleted && <small>Задача удалена из банка. Уберите её из черновика.</small>}
        {!item.taskDeleted && item.newerVersionAvailable && <small>В банке есть новая версия.</small>}
      </div>
      {!exam && <Field label={`Баллы за задачу ${index + 1}`}><input type="number" min={1} max={100} required value={item.maxScore || ''}
        onChange={event => setItems(items.map(row => row.id === item.id ? { ...row, maxScore: Number(event.target.value) } : row))} /></Field>}
      <div className="edu-inline">
        {!exam && <><button type="button" className="edu-button" disabled={index === 0} aria-label={`Поднять задачу ${index + 1}`}
          onClick={() => move(index, -1)}>↑</button>
        <button type="button" className="edu-button" disabled={index === items.length - 1} aria-label={`Опустить задачу ${index + 1}`}
          onClick={() => move(index, 1)}>↓</button></>}
        <button type="button" className="edu-button" aria-label={`Убрать задачу ${exam ? item.position : index + 1}`}
          onClick={() => setItems(items.filter(row => row.id !== item.id))}>Убрать</button>
      </div>
    </div>)}
    {(!exam || layout) && <details className="edu-disclosure" onToggle={event => setPicker(event.currentTarget.open)}>
      <summary>Добавить задачи из банка</summary>
      {picker && subject > 0 && <>
        <div className="edu-fields-grid">
          {slot && <Field label="Позиция в варианте"><select value={slot.id} onChange={event => setPosition(event.target.value)}>
            {layout?.positions.map(row => <option key={row.id} value={row.id}>
              {row.position} · Баллы: {row.maxScore}{items.some(item => item.examPositionId === row.id) ? ' · Заполнена' : ''}
            </option>)}
          </select></Field>}
          <Field label="Поиск по условию"><input value={query} onChange={event => setQuery(event.target.value)} maxLength={1000} /></Field>
          <Field label="Банк"><select value={scope} onChange={event => { setScope(event.target.value); setVariant(''); }}>
            {!bankOwner && <option value="AVAILABLE">Доступные задачи</option>}<option value="IMPORTED">Импортированные</option>
            <option value="OWNED">{bankOwner ? 'Задачи автора черновика' : 'Мои задачи'}</option>
          </select></Field>
          {scope !== 'OWNED' && !!variants.data?.some(row => row.subjectId === subject) &&
            <Field label="Вариант"><select value={variant} onChange={event => setVariant(event.target.value)}>
              <option value="">Все варианты</option>
              {variants.data.filter(row => row.subjectId === subject).map(row =>
                <option key={row.key} value={row.key}>Ларин · ЕГЭ {row.year} · №{row.number}</option>)}
            </select></Field>}
        </div>
        <CursorList<Task> path={path} empty="Задачи не найдены.">{rows => rows.map(task => {
          const previous = items.find(row => slot ? row.examPositionId === slot.id : row.taskId === task.id);
          const taken = !!slot && items.some(row => row.taskId === task.id && row.examPositionId !== slot.id);
          const sameVersion = previous?.taskVersionId === task.versionId;
          return <div className="edu-row" key={task.id}>
            <div className="edu-task-preview edu-grow"><TaskText text={task.statement} /></div>
            <button type="button" className="edu-button" disabled={taken || sameVersion || (!previous && items.length >= 100)}
              onClick={() => add(task, previous)}>{taken ? 'Уже в другой позиции' : sameVersion ? 'Добавлена' :
                previous ? (exam ? 'Заменить задачу' : 'Обновить версию') : 'Добавить задачу'}</button>
          </div>;
        })}</CursorList>
      </>}
    </details>}
    <Feedback message={save.error} />
    <Actions><button type="submit" className="edu-primary" disabled={save.busy || !subject || (exam && !layout) || items.some(item => item.taskDeleted)}>
      {save.busy ? 'Сохраняем…' : 'Сохранить черновик'}
    </button></Actions>
  </form>;
}

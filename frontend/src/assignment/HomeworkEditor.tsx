'use client';

import { useState, type FormEvent } from 'react';
import { type Page, useAction } from '../education/client';
import { Actions, Feedback, Field } from '../education/controls';
import { assignment, formString, MATH_SUBJECT_ID, type Structure, type Subject, type Task, useAssignment, withQuery } from './client';
import { CursorList, TopicPicker } from './controls';
import type { Draft, DraftItem } from './Homework';
import { TaskText } from './TaskEditor';

type ImportVariant = { key: string; year: number; number: number; subjectId: number };

export function HomeworkEditor({ draft, bankOwner, exam, saved }: {
  draft?: Draft; bankOwner?: string; exam: boolean; saved: (value: Draft, publish: boolean) => void;
}) {
  const subject = draft?.subjectId ?? MATH_SUBJECT_ID;
  const [items, setItems] = useState(draft?.items ?? []);
  const [query, setQuery] = useState('');
  const [scope, setScope] = useState(bankOwner ? 'IMPORTED' : 'AVAILABLE');
  const [variant, setVariant] = useState('');
  const [topic, setTopic] = useState<Subject[]>([]);
  const [position, setPosition] = useState('');
  const originalStructure = useAssignment<Structure>(draft?.examDefinitionId && draft.examStructureVersionId
    ? `/exams/${draft.examDefinitionId}/structures/${draft.examStructureVersionId}` : null);
  const layout = originalStructure.data;
  const structured = !!draft?.examStructureVersionId;
  const slot = layout?.positions.find(row => row.id === position) ??
    layout?.positions.find(row => !items.some(item => item.examPositionId === row.id)) ?? layout?.positions[0];
  const variants = useAssignment<ImportVariant[]>('/tasks/variants');
  const save = useAction();
  const bulk = useAction();
  const path = withQuery('/tasks', {
    scope, subjectId: subject, search: query.trim(), variant, limit: 10,
    teacherId: scope === 'OWNED' ? bankOwner : undefined,
    examStructureVersionId: layout?.id, position: slot?.position, topicIds: topic[0]?.id,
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
    setItems(structured ? next.sort((left, right) => left.position - right.position) : next);
    if (slot) setPosition(layout?.positions.find(row => !next.some(item => item.examPositionId === row.id))?.id ?? slot.id);
  }
  async function addTopic() {
    const topicId = topic[0].id;
    const selected = new Set(items.map(item => item.taskId));
    const extra: DraftItem[] = [];
    let cursor: string | undefined;
    do {
      const page: Page<Task> = await assignment(withQuery('/tasks', {
        scope, subjectId: subject, topicIds: topicId, limit: 50, cursor,
        teacherId: scope === 'OWNED' ? bankOwner : undefined,
      }));
      for (const task of page.items) {
        if (selected.has(task.id)) continue;
        selected.add(task.id);
        if (selected.size > 100) throw new Error('В работе может быть до 100 заданий. Выберите отдельные задания из темы.');
        extra.push({ id: task.versionId, taskId: task.id, taskVersionId: task.versionId, position: 0,
          statement: task.statement, maxScore: task.maxScore });
      }
      cursor = page.nextCursor ?? undefined;
    } while (cursor);
    if (!extra.length) throw new Error('В теме нет новых доступных заданий.');
    setItems([...items, ...extra]);
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const publish = (event.nativeEvent as SubmitEvent).submitter?.getAttribute('value') === 'publish';
    const result = {
      title: formString(form, 'title'), description: formString(form, 'description') || null, subjectId: subject,
      expectedRevision: draft?.revision,
      examStructureVersionId: layout?.id,
      durationMinutes: exam && !structured ? Number(form.get('duration')) : undefined,
      items: items.map((item, index) => ({ taskVersionId: item.taskVersionId, position: structured ? item.position : index + 1,
        maxScore: item.maxScore, examPositionId: item.examPositionId })),
    };
    void save.run(async () => saved(await assignment<Draft>(draft ? '/assignment-templates/' + draft.id : '/assignment-templates',
      draft ? 'PUT' : 'POST', result), publish));
  }

  return <form className="edu-form-stack" onSubmit={submit}>
    <h2>{draft ? 'Редактировать черновик' : exam ? 'Новый экзамен' : 'Новая домашка'}</h2>
    <fieldset className="edu-form-stack" disabled={bulk.busy || save.busy} style={{ border: 0, padding: 0, margin: 0 }}>
    <Field label="Название"><input name="title" defaultValue={draft?.title} maxLength={255} required /></Field>
    <Field label="Описание черновика"><textarea name="description" rows={2} defaultValue={draft?.description ?? ''} maxLength={4000} /></Field>
    {exam && !structured && <Field label="Длительность экзамена, мин."><input name="duration" type="number" min={1} max={1440}
      defaultValue={draft?.durationMinutes ?? 60} required /></Field>}
    {structured && <>
      <Feedback message={originalStructure.error} />
      {layout && <p>Структура версии {layout.version} · Заполнено {items.length} из {layout.positions.length} позиций</p>}
    </>}
    <h3>Задания</h3>
    {items.map((item, index) => <div className="edu-row" key={item.id}>
      <div className="edu-grow">
        <strong>Задание {structured ? item.position : index + 1}{structured && ` · Баллы: ${item.maxScore}`}</strong>
        <div className="edu-task-preview"><TaskText text={item.statement} taskVersion={{ id: item.taskId, versionId: item.taskVersionId }} /></div>
        {item.taskDeleted && <small>Задание удалено из банка. Уберите его из черновика.</small>}
        {!item.taskDeleted && item.newerVersionAvailable && <small>В банке есть новая версия.</small>}
      </div>
      {!structured && <Field label={`Баллы за задание ${index + 1}`}><input type="number" min={1} max={100} required value={item.maxScore || ''}
        onChange={event => setItems(items.map(row => row.id === item.id ? { ...row, maxScore: Number(event.target.value) } : row))} /></Field>}
      <div className="edu-inline">
        {!structured && <><button type="button" className="edu-button" disabled={index === 0} aria-label={`Поднять задание ${index + 1}`}
          onClick={() => move(index, -1)}>↑</button>
        <button type="button" className="edu-button" disabled={index === items.length - 1} aria-label={`Опустить задание ${index + 1}`}
          onClick={() => move(index, 1)}>↓</button></>}
        <button type="button" className="edu-button" aria-label={`Убрать задание ${structured ? item.position : index + 1}`}
          onClick={() => setItems(items.filter(row => row.id !== item.id))}>Убрать</button>
      </div>
    </div>)}
    {(!structured || layout) && <details className="edu-disclosure" open>
      <summary>Добавить задания из банка</summary>
      {subject > 0 && <>
        <div className="edu-fields-grid">
          {slot && <Field label="Позиция в варианте"><select value={slot.id} onChange={event => setPosition(event.target.value)}>
            {layout?.positions.map(row => <option key={row.id} value={row.id}>
              {row.position} · Баллы: {row.maxScore}{items.some(item => item.examPositionId === row.id) ? ' · Заполнена' : ''}
            </option>)}
          </select></Field>}
          <Field label="Поиск по условию"><input value={query} onChange={event => setQuery(event.target.value)} maxLength={1000} /></Field>
          <Field label="Банк"><select value={scope} onChange={event => { setScope(event.target.value); setVariant(''); }}>
            {!bankOwner && <option value="AVAILABLE">Доступные задания</option>}<option value="IMPORTED">Импортированные</option>
            <option value="OWNED">{bankOwner ? 'Задания автора черновика' : 'Мои задания'}</option>
          </select></Field>
          {scope !== 'OWNED' && !!variants.data?.some(row => row.subjectId === subject) &&
            <Field label="Вариант"><select value={variant} onChange={event => setVariant(event.target.value)}>
              <option value="">Все варианты</option>
              {variants.data.filter(row => row.subjectId === subject).map(row =>
                <option key={row.key} value={row.key}>Ларин · ЕГЭ {row.year} · №{row.number}</option>)}
            </select></Field>}
        </div>
        <TopicPicker key={subject} subjectId={subject} selected={topic} maximum={1} change={setTopic} />
        {!structured && topic.length > 0 && <div><button type="button" className="edu-button" onClick={() => void bulk.run(addTopic)}>
          {bulk.busy ? 'Добавляем…' : 'Добавить всю тему'}</button></div>}
        <CursorList<Task> key={path} path={path} empty="Задания не найдены.">{rows => rows.map(task => {
          const previous = items.find(row => slot ? row.examPositionId === slot.id : row.taskId === task.id);
          const taken = !!slot && items.some(row => row.taskId === task.id && row.examPositionId !== slot.id);
          const sameVersion = previous?.taskVersionId === task.versionId;
          return <div className="edu-row" key={task.id}>
            <div className="edu-task-preview edu-grow"><TaskText text={task.statement} taskVersion={task} /></div>
            <button type="button" className="edu-button" disabled={taken || sameVersion || (!previous && items.length >= 100)}
              onClick={() => add(task, previous)}>{taken ? 'Уже в другой позиции' : sameVersion ? 'Добавлена' :
                previous ? (structured ? 'Заменить задание' : 'Обновить версию') : 'Добавить задание'}</button>
          </div>;
        })}</CursorList>
      </>}
    </details>}
    <Feedback message={save.error || bulk.error} />
    <Actions><button type="submit" className="edu-button" disabled={!subject || (structured && !layout) || items.some(item => item.taskDeleted)}>
      {save.busy ? 'Сохраняем…' : 'Сохранить черновик'}
    </button>
    {!bankOwner && <button type="submit" value="publish" className="edu-primary"
      disabled={!subject || !items.length || (structured && layout?.positions.length !== items.length) || items.some(item => item.taskDeleted)}>
      Сохранить и выдать
    </button>}</Actions>
    </fieldset>
  </form>;
}

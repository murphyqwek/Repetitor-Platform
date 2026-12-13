'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { Actions, Feedback, Field, Loading, Modal } from '../education/controls';
import { bytes, describe, EducationError, useAction } from '../education/client';
import { assignment, assignmentLink, useAssignment } from './client';
import { convertedScore, formatAnswer, homeworkDate, studentStatusNames, type Answer, type Attachment, type Body, type StudentWork, type WorkItem } from './submissionClient';
import { TaskText } from './TaskEditor';

export function StudentHomework({ id }: { id: string }) {
  const resource = useAssignment<StudentWork>('/submissions/' + id);
  return <>
    <Feedback message={resource.error} />
    {resource.loading && <Loading />}
    {resource.data && <StudentWorkForm key={id} initial={resource.data} />}
  </>;
}

function StudentWorkForm({ initial }: { initial: StudentWork }) {
  const [work, setWork] = useState(initial);
  const [changes, setChanges] = useState<Record<string, Body>>({});
  const [confirm, setConfirm] = useState(false);
  const [confirmStart, setConfirmStart] = useState(false);
  const [notice, setNotice] = useState('');
  const [autoError, setAutoError] = useState('');
  const [timer, setTimer] = useState(() => deadlineSample(initial));
  const [seconds, setSeconds] = useState(() => remaining(timer));
  const pending = useRef<Record<string, Body>>({});
  const revisions = useRef(new Map(initial.items.map(item => [item.id, item.answer.revision])));
  const saves = useRef<Promise<void>>(Promise.resolve());
  const finishedTimer = useRef(false);
  const action = useAction();
  const path = '/submissions/' + work.id;
  const exam = work.mode === 'EXAM';
  const timedOut = exam && work.status === 'IN_PROGRESS' && seconds === 0;
  const editable = work.canEdit && !timedOut;

  function change(item: WorkItem, body: Body) {
    pending.current = { ...pending.current, [item.id]: body };
    setChanges(pending.current);
    setNotice('');
    setAutoError('');
  }
  const updateItem = useCallback((item: WorkItem, change: Partial<WorkItem>) => {
    setWork(previous => ({ ...previous, items: previous.items.map(row => row.id === item.id ? { ...row, ...change } : row) }));
  }, []);
  const save = useCallback((item: WorkItem) => {
    const operation = saves.current.then(async () => {
      const body = pending.current[item.id];
      if (!body) return;
      const cleaned = Object.fromEntries(Object.entries(body).flatMap(([key, value]) => {
        const clean = typeof value === 'string' ? value.trim() : value;
        return clean.length ? [[key, clean]] : [];
      }));
      const answer = await assignment<Answer>(`${path}/items/${item.id}/answer`, 'PUT', {
        body: Object.keys(cleaned).length ? cleaned : null, expectedRevision: revisions.current.get(item.id) ?? item.answer.revision,
      });
      revisions.current.set(item.id, answer.revision);
      updateItem(item, { answer });
      if (pending.current[item.id] === body) {
        const next = { ...pending.current };
        delete next[item.id];
        pending.current = next;
        setChanges(next);
      }
    });
    saves.current = operation.catch(() => {});
    return operation;
  }, [path, updateItem]);

  const apply = useCallback((fresh: StudentWork) => {
    revisions.current = new Map(fresh.items.map(item => [item.id, item.answer.revision]));
    const sample = deadlineSample(fresh);
    setTimer(sample);
    setSeconds(remaining(sample));
    setWork(fresh);
  }, []);
  useEffect(() => {
    if (!timer) return;
    const tick = window.setInterval(() => setSeconds(remaining(timer)), 250);
    return () => window.clearInterval(tick);
  }, [timer]);

  useEffect(() => {
    if (!exam || !editable || action.busy || autoError || !Object.keys(changes).length) return;
    const timeout = window.setTimeout(() => {
      void (async () => {
        for (const item of work.items) await save(item);
      })().catch(error => setAutoError(describe(error)));
    }, 500);
    return () => window.clearTimeout(timeout);
  }, [exam, editable, action.busy, autoError, changes, save, work.items]);

  useEffect(() => {
    if (!timedOut || action.busy || finishedTimer.current) return;
    finishedTimer.current = true;
    setConfirm(false);
    void assignment<StudentWork>(path + '/submit', 'POST').catch(error => {
      if (error instanceof EducationError && error.code === 'DEADLINE_EXPIRED') return assignment<StudentWork>(path);
      throw error;
    }).then(fresh => {
      apply(fresh);
      setAutoError('');
    }).catch(error => setAutoError(describe(error)));
  }, [timedOut, action.busy, path, apply]);

  function start() {
    void action.run(async () => {
      apply(await assignment<StudentWork>(path + '/start', 'POST'));
      setConfirmStart(false);
    });
  }
  function attach(item: WorkItem, file: File) {
    void action.run(async () => {
      const body = new FormData();
      body.append('file', file);
      const uploaded = await assignment<Attachment>(`${path}/items/${item.id}/attachments`, 'POST', body);
      updateItem(item, { attachments: [...item.attachments, uploaded].sort((a, b) => a.position - b.position) });
      setNotice('Файл прикреплён.');
    });
  }
  function detach(item: WorkItem, file: Attachment) {
    void action.run(async () => {
      await assignment(`${path}/items/${item.id}/attachments/${file.id}`, 'DELETE');
      updateItem(item, { attachments: item.attachments.filter(row => row.id !== file.id) });
      setNotice('Файл удалён.');
    });
  }
  function submit() {
    void action.run(async () => {
      for (const item of work.items) await save(item);
      const sent = await assignment<StudentWork>(path + '/submit', 'POST');
      apply(sent);
      setConfirm(false);
      setNotice(sent.status === 'REVIEWED' ? 'Работа сдана. Результат доступен.' : 'Работа отправлена на проверку.');
    });
  }
  function refresh() {
    void action.run(async () => {
      const fresh = await assignment<StudentWork>(path);
      apply(fresh);
      setConfirm(false);
      setNotice('');
      setAutoError('');
    });
  }

  return <div className="edu-form-stack">
    <div className="edu-section-bar"><h2>{work.title}</h2><span className="edu-muted">{studentStatusNames[work.status]}</span></div>
    <p>{work.teacher.displayName} · Срок до {homeworkDate(work.dueAt)}</p>
    {exam && <p>Пробный экзамен · {work.durationMinutes} мин. с начала попытки</p>}
    {exam && work.canStart && work.serverTime && (Date.parse(work.dueAt) - Date.parse(work.serverTime)) / 60000 < (work.durationMinutes ?? 0)
      && <p className="edu-muted">До общего дедлайна осталось меньше времени, чем отведено на попытку.</p>}
    {exam && seconds != null && <p role="timer">{seconds > 0 ? `Осталось времени: ${formatTimer(seconds)}` : 'Время попытки истекло.'}</p>}
    {work.comment && <p>{work.comment}</p>}
    {work.finalScore != null && <p className="edu-success">Итог: {work.finalScore} из {work.maxScore} баллов.</p>}
    {convertedScore(work) && <p>{convertedScore(work)}</p>}
    {work.teacherComment && <p>Комментарий преподавателя: {work.teacherComment}</p>}
    {work.canStart && <Actions><button type="button" className="edu-primary" disabled={action.busy}
      onClick={() => exam ? setConfirmStart(true) : start()}>
      {exam ? 'Начать экзамен' : 'Начать работу'}
    </button></Actions>}
    {confirmStart && <Modal title="Начать экзамен?" close={() => { if (!action.busy) setConfirmStart(false); }}>
      <p>Таймер запустится сразу. Перезагрузка страницы или закрытие вкладки его не остановят.</p>
      <Feedback message={action.error} />
      <Actions><button type="button" className="edu-button" disabled={action.busy} onClick={() => setConfirmStart(false)}>Отмена</button>
        <button type="button" className="edu-primary" disabled={action.busy} onClick={start}>Запустить таймер</button></Actions>
    </Modal>}
    {work.items.map(item => <article className="edu-panel edu-form-stack" key={item.id}>
      <h3>Задание {item.position} · Баллы: {item.maxScore}</h3>
      <TaskText text={item.statement} images={item.images} />
      {editable ? <fieldset className="edu-form-stack" disabled={action.busy}>
        <legend>Ответ на задание {item.position}</legend>
        <AnswerInput item={item} value={changes[item.id] ?? item.answer.body ?? {}} change={body => change(item, body)} />
        <SolutionFiles files={item.attachments} remove={file => detach(item, file)} />
        <Field label={`Файл решения задания ${item.position}`}><input type="file" accept="image/jpeg,image/png,image/webp,application/pdf"
          onChange={event => {
            const file = event.currentTarget.files?.[0];
            event.currentTarget.value = '';
            if (file) attach(item, file);
          }} /></Field>
        {!!changes[item.id] && <Actions><button type="button" className="edu-button"
          onClick={() => void action.run(async () => { await save(item); setAutoError(''); setNotice('Ответ сохранён.'); })}>Сохранить ответ</button></Actions>}
      </fieldset> : <>
        <p>Ваш ответ: {formatAnswer(item, item.answer.body) || (item.attachments.length ? 'в приложенных файлах' : '—')}</p>
        <SolutionFiles files={item.attachments} />
      </>}
      {item.result?.effectiveScore != null && <p>Баллы за задание: {item.result.effectiveScore} из {item.maxScore}.</p>}
      {item.result?.comment && <p>Комментарий преподавателя: {item.result.comment}</p>}
      <Solution item={item} />
    </article>)}
    {notice && <p className="edu-success" role="status">{notice}</p>}
    <Feedback message={action.error || autoError} />
    <Actions>
      <button type="button" className="edu-button" disabled={action.busy} onClick={refresh}>Обновить</button>
      {work.canSubmit && !timedOut && <button type="button" className="edu-primary" disabled={action.busy}
        onClick={() => { setNotice(''); setConfirm(true); }}>Отправить на проверку</button>}
    </Actions>
    {confirm && <Modal title="Отправить работу на проверку?" close={() => { if (!action.busy) setConfirm(false); }}>
      <p>После отправки ответы будут доступны только для просмотра.</p>
      <Feedback message={action.error} />
      <Actions><button type="button" className="edu-button" disabled={action.busy} onClick={() => setConfirm(false)}>Продолжить работу</button>
        <button type="button" className="edu-primary" disabled={action.busy} onClick={submit}>Отправить работу</button></Actions>
    </Modal>}
  </div>;
}

function deadlineSample(work: StudentWork) {
  if (work.mode !== 'EXAM' || work.status !== 'IN_PROGRESS' || !work.serverTime || !work.effectiveDeadlineAt) return null;
  return performance.now() + Date.parse(work.effectiveDeadlineAt) - Date.parse(work.serverTime);
}

function remaining(sample: number | null) {
  return sample == null ? null : Math.max(0, Math.ceil((sample - performance.now()) / 1000));
}

function formatTimer(seconds: number) {
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map(value => value.toString().padStart(2, '0')).join(':');
}

function AnswerInput({ item, value, change }: { item: WorkItem; value: Body; change: (value: Body) => void }) {
  const text = (key: string) => typeof value[key] === 'string' ? value[key] : '';
  switch (item.answerType) {
    case 'TEXT':
    case 'NUMBER':
      return <Field label="Ответ"><input value={text('value')} maxLength={1000} autoComplete="off"
        inputMode={item.answerType === 'NUMBER' ? 'decimal' : 'text'} onChange={event => change({ value: event.target.value })} /></Field>;
    case 'SINGLE_CHOICE':
      return <div className="edu-choice-list">{item.answerConfig.options?.map(option => <label key={option.id}>
        <input type="radio" name={item.id} checked={value.optionId === option.id} onChange={() => change({ optionId: option.id })} />{option.text}
      </label>)}
      {!!value.optionId && <button type="button" className="edu-button" onClick={() => change({})}>Снять выбор</button>}</div>;
    case 'MULTIPLE_CHOICE': {
      const selected = Array.isArray(value.optionIds) ? value.optionIds : [];
      return <div className="edu-choice-list">{item.answerConfig.options?.map(option => <label key={option.id}>
        <input type="checkbox" checked={selected.includes(option.id)} onChange={event => change({
          optionIds: event.target.checked ? [...selected, option.id] : selected.filter(id => id !== option.id),
        })} />{option.text}</label>)}</div>;
    }
    case 'MATCHING':
      return <div className="edu-fields-grid">{item.answerConfig.keys?.map(key => <Field label={key} key={key}>
        <input value={text(key)} maxLength={1000} onChange={event => change({ ...value, [key]: event.target.value })} />
      </Field>)}</div>;
    case 'FILES': return <p className="edu-muted">Приложите решение в PDF или на фото.</p>;
  }
}

export function SolutionFiles({ files, remove }: { files: Attachment[]; remove?: (file: Attachment) => void }) {
  return <>{files.map(file => <div key={file.id} className="edu-row">
    <a className="text-link edu-grow" href={assignmentLink(file.downloadUrl)}>{file.fileName}</a>
    <small>{bytes(file.sizeBytes)}</small>
    {remove && <button className="edu-button" type="button" onClick={() => remove(file)} aria-label={`Удалить файл «${file.fileName}»`}>Удалить</button>}
  </div>)}</>;
}

export function Solution({ item }: { item: WorkItem }) {
  const correct = formatAnswer(item, item.result?.correctAnswer ?? null);
  return <>
    {correct && <p>Правильный ответ: {correct}</p>}
    {item.result?.explanation && <TaskText text={item.result.explanation} images={item.images} />}
  </>;
}

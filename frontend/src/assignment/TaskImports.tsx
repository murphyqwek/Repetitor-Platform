'use client';

import { useEffect, useRef, useState, type FormEvent } from 'react';
import { request, useAction, useCursorPage } from '../education/client';
import { Actions, CursorButtons, Feedback, Field, Loading, Modal } from '../education/controls';
import { assignment, assignmentPath, useAssignment } from './client';
import { CursorList } from './controls';

type Source = { id: number; code: string; name: string };
type ConfigSummary = {
  id: string; sourceId: number; subjectId: number | null; name: string;
  cronExpression: string | null; enabled: boolean; nextRunAt: string | null;
};
type Config = ConfigSummary & { config: { tasks: unknown[] | null; math100Topic?: string | null } };
type Job = {
  id: string; sourceId: number; status: keyof typeof statuses; createdAt: string;
  processedCount: number; createdCount: number; updatedCount: number; skippedCount: number; failedCount: number;
  errorCode: string | null;
};
type ImportError = { id: number; externalKey: string | null; errorCode: string; message: string };

const statuses = {
  PENDING: 'В очереди', PROCESSING: 'В работе', COMPLETED: 'Готово',
  COMPLETED_WITH_ERRORS: 'Готово с ошибками', FAILED: 'Сбой',
};
const importErrorMessages: Record<string, string> = {
  MATH100_IMPORT_FAILED: 'Не удалось подготовить задания из Math100.',
  MATH100_TOPIC_NOT_FOUND: 'Указанная тема не найдена в каталоге Math100.',
  IMPORT_SOURCE_DISABLED: 'Импорт из этого источника приостановлен.',
  INTERRUPTED: 'Импорт прервался до завершения.',
  INVALID_TASK_FORMAT: 'Задание не соответствует формату импорта.',
  INVALID_REQUEST: 'Данные задания не прошли проверку.',
  INVALID_ANSWER_FORMAT: 'Некорректный формат ответа на задание.',
  INVALID_SCORE: 'Максимальный балл за задание должен быть от 1 до 100.',
  EXAM_POSITION_MISMATCH: 'Позиция экзамена не подходит к предмету или типу проверки задания.',
  ATTACHMENT_LIMIT_EXCEEDED: 'Изображения задания превышают лимит в 50 МБ.',
  TASK_WRITE_FAILED: 'Не удалось сохранить задание.',
};
const math100ErrorDetails = [
  ['Could not load Math100 page ', 'Не удалось загрузить страницу Math100 '],
  ['Math100 task content was not found at ', 'На странице Math100 не найдено условие задания '],
  ['No Math100 tasks in topic ', 'В Math100 не найдены задания по теме '],
  ['Duplicate Math100 task ', 'В Math100 повторяется задание '],
  ['Empty Math100 task ', 'У задания Math100 отсутствует условие '],
  ['Math100 catalog has no topics', 'В каталоге Math100 не найдены темы'],
  ['Unexpected Math100 task link', 'В каталоге Math100 обнаружена некорректная ссылка на задание'],
] as const;

function importErrorMessage(error: ImportError) {
  if (error.errorCode === 'MATH100_IMPORT_FAILED') {
    const detail = math100ErrorDetails.find(([prefix]) => error.message.startsWith(prefix));
    if (detail) return `${detail[1]}${error.message.slice(detail[0].length)}.`;
  }
  return importErrorMessages[error.errorCode] ?? 'Не удалось обработать данные импорта.';
}

const mathematicsSubjectId = 1;
const date = new Intl.DateTimeFormat('ru', { dateStyle: 'short', timeStyle: 'short', timeZone: 'Europe/Moscow' });
export function TaskImports() {
  const sources = useAssignment<{ items: Source[] }>('/import-sources');
  const configs = useCursorPage<ConfigSummary>(assignmentPath('/import-configs'));
  const jobs = useCursorPage<Job>(assignmentPath('/import-jobs'));
  const [editing, setEditing] = useState<{ sourceId: number; config?: Config }>();
  const [removing, setRemoving] = useState<ConfigSummary>();
  const [selected, setSelected] = useState<Job>();
  const action = useAction();
  const keys = useRef(new Map<string, string>());
  const list = sources.data?.items.filter(source => source.code === 'FILE' || source.code === 'MATH100') ?? [];
  const fileSource = list.find(source => source.code === 'FILE');
  const math100Source = list.find(source => source.code === 'MATH100');
  const editingSource = list.find(source => source.id === editing?.sourceId);
  const configItems = configs.data?.items.filter(config => config.subjectId === mathematicsSubjectId
    && list.some(source => source.id === config.sourceId));
  const jobItems = jobs.data?.items.filter(job => list.some(source => source.id === job.sourceId));
  const polling = jobItems?.some(job => job.status === 'PENDING' || job.status === 'PROCESSING')
    || configItems?.some(config => config.enabled);
  const reloadJobs = jobs.reload;

  useEffect(() => {
    if (!polling) return;
    const timer = window.setInterval(reloadJobs, 3500);
    return () => window.clearInterval(timer);
  }, [polling, reloadJobs]);

  function enqueue(path: string) {
    void action.run(async () => {
      const key = keys.current.get(path) ?? crypto.randomUUID();
      keys.current.set(path, key);
      await request(assignmentPath(path), 'POST', undefined, undefined, key);
      keys.current.delete(path);
      jobs.reset();
    });
  }

  return <>
    <Feedback message={sources.error || configs.error || jobs.error || action.error} />
    {(sources.loading || configs.loading) && <Loading />}
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Импорт заданий</h2></div>
      <div className="edu-inline">
        <button className="edu-primary" disabled={!fileSource}
          onClick={() => fileSource && setEditing({ sourceId: fileSource.id })}>Загрузить задания из JSON</button>
        <button className="edu-button" disabled={!math100Source}
          onClick={() => math100Source && setEditing({ sourceId: math100Source.id })}>Настроить импорт Math100</button>
        <button className="edu-primary" disabled={!math100Source || action.busy} title="Импортировать все темы Math100"
          onClick={() => enqueue('/import-sources/math100/run')}>Запустить парсинг Math100</button>
      </div>
    </section>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Наборы заданий</h2></div>
      {sources.data && configItems?.length === 0 && <p className="edu-muted">Наборов пока нет</p>}
      {configItems?.map(config => <div className="edu-row" key={config.id}>
        <div className="edu-grow"><strong>{config.name}</strong><small>
          {config.nextRunAt ? `Следующий запуск: ${date.format(new Date(config.nextRunAt))}` : 'Ручной запуск'}
        </small></div>
        <button className="edu-primary" disabled={action.busy}
          onClick={() => enqueue(`/import-configs/${config.id}/run`)}>Запустить</button>
        <button className="edu-button" disabled={action.busy} onClick={() => void action.run(async () =>
          setEditing({ sourceId: config.sourceId, config: await assignment<Config>(`/import-configs/${config.id}`) }))}>Изменить</button>
        <button className="edu-button" disabled={action.busy} onClick={() => setRemoving(config)}>Удалить</button>
      </div>)}
      <CursorButtons previous={configs.previous} next={configs.next} loading={configs.loading} />
    </section>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Запуски импорта</h2><button className="edu-button" onClick={jobs.reload}>Обновить</button></div>
      {jobs.loading && <Loading />}
      {sources.data && jobItems?.length === 0 && <p className="edu-muted">Запусков пока нет</p>}
      {jobItems?.map(job => <div className="edu-row" key={job.id}>
        <div className="edu-grow"><strong>{[statuses[job.status], list.find(source => source.id === job.sourceId)?.name].filter(Boolean).join(' · ')}</strong>
          <small>{date.format(new Date(job.createdAt))} · Создано {job.createdCount} · Обновлено {job.updatedCount}
            {' · '}Пропущено {job.skippedCount} · Ошибок {job.failedCount + Number(Boolean(job.errorCode))}</small></div>
        {(job.failedCount > 0 || job.errorCode) && <button className="edu-button" onClick={() => setSelected(job)}>Ошибки</button>}
        {(job.status === 'COMPLETED_WITH_ERRORS' || job.status === 'FAILED') &&
          <button className="edu-button" disabled={action.busy}
            onClick={() => enqueue(`/import-jobs/${job.id}/retry`)}>Повторить</button>}
      </div>)}
      <CursorButtons previous={jobs.previous} next={jobs.next} loading={jobs.loading} />
    </section>
    {editing && editingSource && <ConfigEditor config={editing.config} source={editingSource}
      close={() => setEditing(undefined)} saved={() => { setEditing(undefined); configs.reset(); }} />}
    {removing && <Modal title="Удалить набор?" close={() => setRemoving(undefined)}>
      <p>{removing.name}</p><Feedback message={action.error} />
      <Actions><button className="edu-destructive" disabled={action.busy} onClick={() => void action.run(async () => {
        await assignment(`/import-configs/${removing.id}`, 'DELETE');
        setRemoving(undefined);
        configs.reload();
      })}>Удалить</button></Actions>
    </Modal>}
    {selected && <Modal title="Ошибки импорта" close={() => setSelected(undefined)}>
      <CursorList<ImportError> path={`/import-jobs/${selected.id}/errors`} empty="Подробностей пока нет.">{rows =>
        rows.map(error => <div key={error.id} className="edu-row"><div className="edu-grow">
          <strong>{importErrorMessage(error)}</strong>
          <small>{error.errorCode}{error.externalKey && ` · Задание ${error.externalKey}`}</small>
        </div></div>)}</CursorList>
    </Modal>}
  </>;
}

function ConfigEditor({ config, source, close, saved }: {
  config?: Config; source: Source;
  close: () => void; saved: () => void;
}) {
  const action = useAction();
  const math100 = source.code === 'MATH100';
  const [name, setName] = useState(config?.name || (math100 ? 'Math100' : ''));
  const [content, setContent] = useState(config?.config.tasks ? JSON.stringify(config.config.tasks, null, 2) : '');

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void action.run(async () => {
      let payload: Config['config'];
      if (math100) {
        payload = { tasks: null, math100Topic: String(form.get('math100Topic') || '').trim() || null };
      } else {
        let tasks: unknown;
        try { tasks = JSON.parse(content); }
        catch { throw new Error('Проверьте синтаксис JSON.'); }
        if (!Array.isArray(tasks) || !tasks.length || tasks.length > 100)
          throw new Error('Нужен JSON-массив от 1 до 100 заданий.');
        payload = { tasks };
      }
      await assignment(config ? `/import-configs/${config.id}` : '/import-configs', config ? 'PUT' : 'POST',
        { sourceId: source.id, subjectId: mathematicsSubjectId, name, config: payload, cronExpression: String(form.get('cron') || '').trim() || null,
          enabled: form.has('enabled') });
      saved();
    });
  }

  return <Modal title={config ? 'Изменить набор' : 'Новый набор заданий'} close={close}>
    <form className="edu-form-stack" onSubmit={submit}>
      <Field label="Название"><input value={name} onChange={event => setName(event.target.value)} required maxLength={120} /></Field>
      {math100 ? <Field label="Код темы (пусто — все темы)">
        <input name="math100Topic" placeholder="2_2" pattern="[0-9]+_[0-9]+" maxLength={16}
          defaultValue={config?.config.math100Topic ?? ''} />
      </Field> : <>
        <Field label="Загрузить файл JSON"><input type="file" accept=".json,application/json" onChange={event => {
          const file = event.target.files?.[0];
          if (!file) return;
          void action.run(async () => {
            if (file.size > 2_000_000) throw new Error('Файл должен быть меньше 2 МБ.');
            setContent(await file.text());
          });
        }} /></Field>
        <Field label="Задания в JSON"><textarea value={content} onChange={event => setContent(event.target.value)}
          rows={8} required maxLength={2_000_000} /></Field>
      </>}
      <Field label="Расписание cron в UTC"><input name="cron" placeholder="0 0 3 * * MON" maxLength={120}
        defaultValue={config?.cronExpression ?? ''} /></Field>
      <label className="edu-inline"><input type="checkbox" name="enabled" defaultChecked={config?.enabled} />Запускать по расписанию</label>
      <Feedback message={action.error} />
      <Actions><button type="submit" className="edu-primary" disabled={action.busy}>Сохранить набор</button></Actions>
    </form>
  </Modal>;
}

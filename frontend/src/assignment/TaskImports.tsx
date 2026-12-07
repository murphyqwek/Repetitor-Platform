'use client';

import { useEffect, useRef, useState, type FormEvent } from 'react';
import { request, useAction, useCursorPage } from '../education/client';
import { Actions, CursorButtons, Feedback, Field, Loading, Modal } from '../education/controls';
import { assignment, assignmentPath, useAssignment, type Subject } from './client';
import { CursorList } from './controls';
import { LarinImport } from './LarinImport';

type Source = { id: number; code: string; name: string; enabled: boolean };
type ConfigSummary = {
  id: string; sourceId: number; subjectId: number | null; name: string;
  cronExpression: string | null; enabled: boolean; nextRunAt: string | null;
};
type Config = ConfigSummary & { config: { tasks: unknown[] | null; math100Topic?: string | null } };
type Job = {
  id: string; configId: string; sourceId: number; status: keyof typeof statuses; createdAt: string;
  processedCount: number; createdCount: number; updatedCount: number; skippedCount: number; failedCount: number;
  errorCode: string | null;
};
type ImportError = { id: number; externalKey: string | null; errorCode: string; message: string };

const statuses = {
  PENDING: 'В очереди', PROCESSING: 'В работе', COMPLETED: 'Готово',
  COMPLETED_WITH_ERRORS: 'Готово с ошибками', FAILED: 'Сбой',
};
const date = new Intl.DateTimeFormat('ru', { dateStyle: 'short', timeStyle: 'short', timeZone: 'Europe/Moscow' });
export function TaskImports({ subjects }: { subjects: Subject[] }) {
  const sources = useAssignment<{ items: Source[] }>('/import-sources');
  const configs = useCursorPage<ConfigSummary>(assignmentPath('/import-configs'));
  const jobs = useCursorPage<Job>(assignmentPath('/import-jobs'));
  const [editing, setEditing] = useState<Config | 'new' | 'math100'>();
  const [subjectId, setSubjectId] = useState(0);
  const [larin, setLarin] = useState(false);
  const [removing, setRemoving] = useState<ConfigSummary>();
  const [selected, setSelected] = useState<Job>();
  const action = useAction();
  const keys = useRef(new Map<string, string>());
  const list = sources.data?.items ?? [];
  const larinEnabled = list.some(source => source.code === 'LARIN' && source.enabled);
  const math100Source = list.find(source => source.code === 'MATH100');
  const polling = jobs.data?.items.some(job => job.status === 'PENDING' || job.status === 'PROCESSING')
    || configs.data?.items.some(config => config.enabled);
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
      <div className="edu-form-stack">
        <Field label="Предмет импорта"><select value={subjectId} onChange={event => setSubjectId(Number(event.target.value))}>
          <option value={0}>Выберите предмет</option>
          {subjects.map(subject => <option key={subject.id} value={subject.id}>{subject.name}</option>)}
        </select></Field>
        <div className="edu-inline">
          <button className="edu-primary" disabled={subjectId !== 1 || !larinEnabled}
            onClick={() => setLarin(true)}>Импортировать вариант Ларина</button>
          <button className="edu-button" disabled={!subjectId || !list.length}
            onClick={() => setEditing('new')}>Загрузить задачи из JSON</button>
          <button className="edu-button" disabled={subjectId !== 1 || !math100Source?.enabled}
            onClick={() => setEditing('math100')}>Настроить импорт Math100</button>
        </div>
        {subjectId !== 0 && subjectId !== 1 && <p className="edu-muted">Варианты Ларина доступны по математике.</p>}
      </div>
    </section>
    {sources.data && <details className="edu-panel edu-disclosure">
      <summary>Источники импорта</summary>
      {list.map(source => <div key={source.id} className="edu-row">
        <div className="edu-grow"><strong>{source.name}</strong><small>{source.enabled ? 'Включён' : 'Выключен'}</small></div>
        <button className="edu-button" disabled={action.busy} onClick={() => void action.run(async () => {
          await assignment(`/import-sources/${source.id}`, 'PATCH', { enabled: !source.enabled });
          sources.reload();
        })}>{source.enabled ? 'Выключить' : 'Включить'}</button>
      </div>)}
    </details>}
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Наборы задач</h2></div>
      {configs.data?.items.length === 0 && <p className="edu-muted">Наборов пока нет</p>}
      {configs.data?.items.map(config => <div className="edu-row" key={config.id}>
        <div className="edu-grow"><strong>{config.name}</strong><small>
          {subjects.find(subject => subject.id === config.subjectId)?.name}
          {config.subjectId && ' · '}
          {config.nextRunAt ? `Следующий запуск: ${date.format(new Date(config.nextRunAt))}` : 'Ручной запуск'}
        </small></div>
        <button className="edu-primary" disabled={action.busy || !list.find(source => source.id === config.sourceId)?.enabled}
          onClick={() => enqueue(`/import-configs/${config.id}/run`)}>Запустить</button>
        <button className="edu-button" disabled={action.busy} onClick={() => void action.run(async () =>
          setEditing(await assignment<Config>(`/import-configs/${config.id}`)))}>Изменить</button>
        <button className="edu-button" disabled={action.busy} onClick={() => setRemoving(config)}>Удалить</button>
      </div>)}
      <CursorButtons previous={configs.previous} next={configs.next} loading={configs.loading} />
    </section>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Запуски импорта</h2><button className="edu-button" onClick={jobs.reload}>Обновить</button></div>
      {jobs.loading && <Loading />}
      {jobs.data?.items.length === 0 && <p className="edu-muted">Запусков пока нет</p>}
      {jobs.data?.items.map(job => <div className="edu-row" key={job.id}>
        <div className="edu-grow"><strong>{[statuses[job.status], list.find(source => source.id === job.sourceId)?.name].filter(Boolean).join(' · ')}</strong>
          <small>{date.format(new Date(job.createdAt))} · Создано {job.createdCount} · Обновлено {job.updatedCount}
            {' · '}Пропущено {job.skippedCount} · Ошибок {job.failedCount}</small></div>
        {(job.failedCount > 0 || job.errorCode) && <button className="edu-button" onClick={() => setSelected(job)}>Ошибки</button>}
        {(job.status === 'COMPLETED_WITH_ERRORS' || job.status === 'FAILED') &&
          <button className="edu-button" disabled={action.busy || !list.find(source => source.id === job.sourceId)?.enabled}
            onClick={() => enqueue(`/import-jobs/${job.id}/retry`)}>Повторить</button>}
      </div>)}
      <CursorButtons previous={jobs.previous} next={jobs.next} loading={jobs.loading} />
    </section>
    {larin && <LarinImport subjectId={subjectId} close={() => setLarin(false)} saved={() => {
      setLarin(false);
      configs.reset();
      jobs.reset();
    }} />}
    {editing && <ConfigEditor config={typeof editing === 'object' ? editing : undefined} sources={list} subjects={subjects}
      initialSubject={subjectId} initialSource={editing === 'math100' ? math100Source?.id : undefined}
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
          <strong>{error.externalKey || error.errorCode}</strong><small>{error.message}</small>
        </div></div>)}</CursorList>
    </Modal>}
  </>;
}

function ConfigEditor({ config, sources, subjects, initialSubject, initialSource, close, saved }: {
  config?: Config; sources: Source[]; subjects: Subject[]; initialSubject: number; initialSource?: number;
  close: () => void; saved: () => void;
}) {
  const action = useAction();
  const fixedSource = config?.sourceId ?? initialSource;
  const allowed = sources.filter(source => fixedSource ? source.id === fixedSource : !['LARIN', 'MATH100'].includes(source.code));
  const [sourceId, setSourceId] = useState(fixedSource || allowed.find(source => source.code === 'FILE')?.id || allowed[0]?.id || 0);
  const math100 = allowed.some(source => source.id === sourceId && source.code === 'MATH100');
  const [subjectId, setSubjectId] = useState(config?.subjectId ?? initialSubject);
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
          throw new Error('Нужен JSON-массив от 1 до 100 задач.');
        payload = { tasks };
      }
      await assignment(config ? `/import-configs/${config.id}` : '/import-configs', config ? 'PUT' : 'POST',
        { sourceId, subjectId, name, config: payload, cronExpression: String(form.get('cron') || '').trim() || null,
          enabled: form.has('enabled') });
      saved();
    });
  }

  return <Modal title={config ? 'Изменить набор' : 'Новый набор задач'} close={close}>
    <form className="edu-form-stack" onSubmit={submit}>
      <Field label="Название"><input value={name} onChange={event => setName(event.target.value)} required maxLength={120} /></Field>
      <Field label="Источник"><select value={sourceId} disabled={!!fixedSource} onChange={event => setSourceId(Number(event.target.value))}>
        {allowed.map(source => <option key={source.id} value={source.id}>{source.name}</option>)}
      </select></Field>
      <Field label="Предмет"><select value={subjectId || ''} required disabled={math100} onChange={event => setSubjectId(Number(event.target.value))}>
        <option value="">Выберите предмет</option>
        {subjects.map(subject => <option key={subject.id} value={subject.id}>{subject.name}</option>)}
      </select></Field>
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
        <Field label="Задачи в JSON"><textarea value={content} onChange={event => setContent(event.target.value)}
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

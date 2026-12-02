'use client';

import { useState, type FormEvent } from 'react';
import { ArrowLeft, Plus } from 'lucide-react';
import { useAction } from '../education/client';
import { Feedback, Field, Loading, Modal } from '../education/controls';
import { assignment, formString, type CheckMode, type ExamDetail, type ExamType, type Scale, type ScaleDetail,
  type ScaleValue, type ScaleVersion, type Structure, type Subject, type Topic, useAssignment, withQuery } from './client';
import { CursorList, ExamPicker, StructurePicker, TopicPicker } from './controls';

export function ExamCatalog({ admin, subjects }: { admin: boolean; subjects: Subject[] }) {
  const [section, setSection] = useState<'exams' | 'topics'>('exams');
  const [exam, setExam] = useState('');
  const [create, setCreate] = useState(false);
  const types = useAssignment<ExamType[]>('/exam-types');
  return <>
    <nav className="edu-tabs" aria-label="Справочники">
      <button aria-pressed={section === 'exams'} onClick={() => setSection('exams')}>Экзамены</button>
      <button aria-pressed={section === 'topics'} onClick={() => setSection('topics')}>Темы</button>
    </nav>
    {section === 'exams' && (exam
      ? <ExamPanel key={exam} id={exam} types={types.data ?? []} admin={admin} back={() => setExam('')} />
      : <section className="edu-panel"><div className="edu-section-bar"><h2>Экзамены</h2>
        {admin && <button className="edu-primary" disabled={!types.data?.length} onClick={() => setCreate(true)}><Plus />Новый экзамен</button>}</div>
        <Feedback message={types.error} /><ExamPicker examId={exam} choose={setExam} /></section>)}
    {section === 'topics' && <Topics subjects={subjects} admin={admin} />}
    {create && types.data && <StructureForm types={types.data} close={() => setCreate(false)} saved={id => {
      setExam(id); setCreate(false);
    }} />}
  </>;
}

function Topics({ subjects, admin }: { subjects: Subject[]; admin: boolean }) {
  const [filter, setFilter] = useState({ subjectId: '', search: '', active: '' });
  const [edit, setEdit] = useState<Topic | 'create'>();
  const [revision, setRevision] = useState(0);
  const path = withQuery('/topics', filter);
  return <section className="edu-panel">
    <div className="edu-section-bar"><h2>Темы</h2>
      {admin && <button className="edu-primary" disabled={!subjects.length} onClick={() => setEdit('create')}><Plus />Новая тема</button>}</div>
    <form className="edu-form-bar" onSubmit={event => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      setFilter({ subjectId: formString(form, 'subjectId'), search: formString(form, 'search'), active: formString(form, 'active') });
    }}>
      <Field label="Предмет"><select name="subjectId"><option value="">Все</option>{subjects.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></Field>
      <Field label="Название"><input name="search" maxLength={200} /></Field>
      <Field label="Статус"><select name="active"><option value="">Все</option><option value="true">Активные</option><option value="false">Неактивные</option></select></Field>
      <button className="edu-button">Найти</button>
    </form>
    <CursorList<Topic> key={`${path}:${revision}`} path={path} empty="Темы не найдены.">{items => items.map(item => <div key={item.id} className="edu-row">
      <div className="edu-grow"><strong>{item.name}</strong><small>{subjects.find(subject => subject.id === item.subjectId)?.name}
        {!item.isActive && ' · неактивна'}</small></div>
      {admin && <button className="edu-button" onClick={() => setEdit(item)}>Редактировать</button>}
    </div>)}</CursorList>
    {edit && <TopicForm topic={edit === 'create' ? undefined : edit} subjects={subjects} close={() => setEdit(undefined)} saved={() => {
      setEdit(undefined); setRevision(value => value + 1);
    }} />}
  </section>;
}

function TopicForm({ topic, subjects, close, saved }: { topic?: Topic; subjects: Subject[]; close: () => void; saved: () => void }) {
  const action = useAction(saved);
  const [confirm, setConfirm] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = formString(form, 'name');
    void action.run(() => topic ? assignment(`/topics/${topic.id}`, 'PATCH', { name, isActive: form.get('active') === 'on' })
      : assignment('/topics', 'POST', { name, subjectId: Number(form.get('subject')) }));
  }
  return <Modal title={topic ? 'Редактировать тему' : 'Новая тема'} close={close}><form className="edu-form-stack" onSubmit={submit}>
    {!topic && <Field label="Предмет"><select name="subject" required>{subjects.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></Field>}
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

function ExamPanel({ id, types, admin, back }: { id: string; types: ExamType[]; admin: boolean; back: () => void }) {
  const root = `/exams/${id}`;
  const exam = useAssignment<ExamDetail>(root);
  const [version, setVersion] = useState('');
  const history = useAssignment<Structure>(version ? `${root}/structures/${version}` : null);
  const [showHistory, setShowHistory] = useState(false);
  const [add, setAdd] = useState(false);
  const type = types.find(item => item.id === exam.data?.examTypeId);
  const active = version ? history.data : exam.data?.structure;
  return <>
    <button className="edu-back" onClick={back}><ArrowLeft />Экзамены</button>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>{type?.name || 'Экзамен'} {exam.data?.year}</h2>
        {admin && exam.data && type && <button className="edu-primary" onClick={() => setAdd(true)}>Новая версия структуры</button>}</div>
      <Feedback message={exam.error || history.error} />
      {(exam.loading || history.loading) && <Loading />}
      {active && <><p>Версия {active.version} · {active.durationMinutes} мин · {active.maxScore} баллов</p>
        {active.positions.map(item => <div key={item.id} className="edu-row">
          <strong>№ {item.position}</strong><span>{item.maxScore} баллов</span>
          <span className="edu-muted">{item.checkMode === 'AUTOMATIC' ? 'Автоматическая' : 'Ручная проверка'}</span>
          <span className="edu-grow">{item.topics.map(topic => topic.name).join(', ')}</span>
        </div>)}</>}
      {exam.data && <details className="edu-disclosure" onToggle={event => setShowHistory(event.currentTarget.open)}>
        <summary>Версии структуры</summary>
        {showHistory && <StructurePicker key={exam.data.currentStructureVersionId} examId={id}
          selected={version || exam.data.currentStructureVersionId} choose={item => setVersion(item.id === exam.data?.currentStructureVersionId ? '' : item.id)} />}
      </details>}
    </section>
    {exam.data && type && <Scales exam={exam.data} type={type} admin={admin} />}
    {add && exam.data && <StructureForm types={types} exam={exam.data} close={() => setAdd(false)} saved={() => {
      setAdd(false); setVersion(''); exam.reload();
    }} />}
  </>;
}

type PositionDraft = { id: string; maxScore: number; mode: CheckMode; topics: Subject[] };
function StructureForm({ types, exam, close, saved }: {
  types: ExamType[]; exam?: ExamDetail; close: () => void; saved: (id: string) => void;
}) {
  const [typeId, setTypeId] = useState(exam?.examTypeId ?? types[0]?.id ?? 0);
  const subjectId = types.find(item => item.id === typeId)?.subjectId ?? 0;
  const [positions, setPositions] = useState<PositionDraft[]>(exam?.structure.positions.map(item => ({
    id: item.id, maxScore: item.maxScore, mode: item.checkMode, topics: item.topics,
  })) ?? [{ id: 'first', maxScore: 1, mode: 'AUTOMATIC', topics: [] }]);
  const action = useAction();
  function update(id: string, patch: Partial<PositionDraft>) {
    setPositions(items => items.map(item => item.id === id ? { ...item, ...patch } : item));
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const structure = { durationMinutes: Number(form.get('duration')), positions: positions.map((item, index) => ({
      position: index + 1, maxScore: item.maxScore, checkMode: item.mode, topicIds: item.topics.map(topic => topic.id),
    })) };
    void action.run(async () => {
      if (exam) {
        await assignment(`/exams/${exam.id}/structures`, 'POST', { structure, expectedStructureVersionId: exam.currentStructureVersionId });
        saved(exam.id);
      } else {
        const result = await assignment<ExamDetail>('/exams', 'POST', { examTypeId: typeId, year: Number(form.get('year')), structure });
        saved(result.id);
      }
    });
  }
  return <Modal title={exam ? 'Новая версия структуры' : 'Новый экзамен'} close={close} wide>
    <form className="edu-form-stack" onSubmit={submit}>
      <div className="edu-fields-grid">{!exam && <>
        <Field label="Тип экзамена"><select value={typeId} onChange={event => {
          setTypeId(Number(event.target.value)); setPositions(items => items.map(item => ({ ...item, topics: [] })));
        }}>{types.map(type => <option key={type.id} value={type.id}>{type.name}</option>)}</select></Field>
        <Field label="Год"><input name="year" type="number" min={1} max={32767} defaultValue={new Date().getFullYear()} required /></Field>
      </>}
        <Field label="Продолжительность, мин"><input name="duration" type="number" min={1} max={1440}
          defaultValue={exam?.structure.durationMinutes ?? 90} required /></Field>
      </div>
      {positions.map((item, index) => <fieldset className="edu-disclosure" key={item.id}><legend>Позиция {index + 1}</legend>
        <div className="edu-fields-grid">
          <Field label="Максимальный балл"><input type="number" min={1} max={100} required value={item.maxScore || ''}
            onChange={event => update(item.id, { maxScore: Number(event.target.value) })} /></Field>
          <Field label="Проверка"><select value={item.mode} onChange={event => update(item.id, { mode: event.target.value as CheckMode })}>
            <option value="AUTOMATIC">Автоматическая</option><option value="MANUAL">Ручная</option></select></Field>
        </div>
        <TopicPicker key={subjectId} subjectId={subjectId} selected={item.topics} maximum={500} change={topics => update(item.id, { topics })} />
        {positions.length > 1 && <button type="button" className="edu-button" onClick={() => setPositions(items => items.filter(row => row.id !== item.id))}>Убрать позицию</button>}
      </fieldset>)}
      <div>{positions.length < 100 && <button type="button" className="edu-button" onClick={() => setPositions(items =>
        [...items, { id: crypto.randomUUID(), mode: 'AUTOMATIC', maxScore: 1, topics: [] }])}>Добавить позицию</button>}</div>
      <Feedback message={action.error} />
      <div><button className="edu-primary" disabled={action.busy || !subjectId}>Сохранить структуру</button></div>
    </form>
  </Modal>;
}

function Scales({ exam, type, admin }: { exam: ExamDetail; type: ExamType; admin: boolean }) {
  const list = useAssignment<Scale[]>(`/exams/${exam.id}/scales`);
  const [selected, setSelected] = useState('');
  const [create, setCreate] = useState(false);
  const [edit, setEdit] = useState(false);
  const [version, setVersion] = useState('');
  const root = selected ? `/grading-scales/${selected}` : null;
  const detail = useAssignment<ScaleDetail>(root);
  const historical = useAssignment<ScaleVersion>(root && version ? `${root}/versions/${version}` : null);
  const active = version ? historical.data : detail.data?.version;
  const saved = () => { setCreate(false); setEdit(false); setVersion(''); list.reload(); detail.reload(); };
  return <section className="edu-panel">
    <div className="edu-section-bar"><h2>Шкалы оценивания</h2>
      {admin && <button className="edu-primary" onClick={() => setCreate(true)}>Новая шкала</button>}</div>
    <Feedback message={list.error || detail.error || historical.error} />
    {(list.loading || detail.loading || historical.loading) && <Loading />}
    {list.data?.length === 0 && <p className="edu-muted">Шкал пока нет.</p>}
    <div className="edu-inline">{list.data?.map(item => <button key={item.id} className="edu-button" aria-pressed={selected === item.id}
      onClick={() => { setSelected(item.id); setVersion(''); }}>{item.name}</button>)}</div>
    {root && detail.data && <>
      <div className="edu-section-bar"><h3>{detail.data.name}</h3>
        {admin && <button className="edu-button" onClick={() => setEdit(true)}>Новая версия шкалы</button>}</div>
      <CursorList<ScaleVersion> key={detail.data.currentVersionId} path={`${root}/versions`} empty="Версий пока нет.">{items =>
        <div className="edu-choice-list">{items.map(item => <button key={item.id} className="edu-button"
          aria-pressed={version === item.id || (!version && item.id === detail.data?.currentVersionId)}
          onClick={() => setVersion(item.id === detail.data?.currentVersionId ? '' : item.id)}>Версия {item.version}</button>)}</div>}</CursorList>
      {active && <ScaleValues key={active.id} values={active.values} profile={type.code === 'EGE_PROFILE'} />}
    </>}
    {create && <ScaleForm exam={exam} type={type} close={() => setCreate(false)} saved={saved} />}
    {edit && detail.data && <ScaleForm exam={exam} type={type} scale={detail.data} close={() => setEdit(false)} saved={saved} />}
  </section>;
}

function ScaleValues({ values, profile }: { values: ScaleValue[]; profile: boolean }) {
  const [page, setPage] = useState(0);
  return <>
    <table className="edu-score-table"><thead><tr><th>Первичный балл</th><th>{profile ? 'Тестовый балл' : 'Оценка'}</th></tr></thead>
      <tbody>{values.slice(page * 20, (page + 1) * 20).map(value => <tr key={value.primaryScore}>
        <td>{value.primaryScore}</td><td>{profile ? value.testScore : value.schoolMark}</td>
      </tr>)}</tbody></table>
    {values.length > 20 && <div className="edu-inline edu-pagination">
      <button className="edu-button" disabled={page === 0} onClick={() => setPage(value => value - 1)}>Назад</button>
      <button className="edu-button" disabled={(page + 1) * 20 >= values.length} onClick={() => setPage(value => value + 1)}>Далее</button>
    </div>}
  </>;
}

function ScaleForm({ exam, type, scale, close, saved }: {
  exam: ExamDetail; type: ExamType; scale?: ScaleDetail; close: () => void; saved: () => void;
}) {
  const profile = type.code === 'EGE_PROFILE';
  const [structure, setStructure] = useState<Structure>(exam.structure);
  const action = useAction(saved);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void action.run(async () => {
      const scores = formString(form, 'values').split(/[\s,;]+/).filter(Boolean).map(Number);
      if (scores.length !== structure.maxScore + 1) throw new Error(`Укажите ${structure.maxScore + 1} значений, начиная с нулевого балла.`);
      if (scores.some((score, index) => !Number.isInteger(score) || score < (profile ? 0 : 2)
        || score > (profile ? 100 : 5) || (index > 0 && score < scores[index - 1]))) {
        throw new Error('В шкале нужны целые значения допустимого диапазона в порядке возрастания.');
      }
      const values = scores.map((score, primaryScore) => ({ primaryScore, [profile ? 'testScore' : 'schoolMark']: score }));
      const body = { structureVersionId: structure.id, values };
      if (scale) await assignment(`/grading-scales/${scale.id}/versions`, 'POST', { ...body, expectedVersionId: scale.currentVersionId });
      else await assignment(`/exams/${exam.id}/scales`, 'POST', { ...body, name: formString(form, 'name') });
    });
  }
  return <Modal title={scale ? 'Новая версия шкалы' : 'Новая шкала'} close={close}>
    <form className="edu-form-stack" onSubmit={submit}>
      {!scale && <Field label="Название шкалы"><input name="name" required maxLength={200} /></Field>}
      <details className="edu-disclosure"><summary>Структура · версия {structure.version}</summary>
        <StructurePicker examId={exam.id} selected={structure.id} choose={setStructure} /></details>
      <Field label={`${profile ? 'Тестовые баллы' : 'Оценки'} для первичных баллов от 0 до ${structure.maxScore}`}>
        <textarea key={structure.id} name="values" rows={6} required placeholder={profile ? '0, 5, 10, …' : '2, 2, 3, 4, …'}
          defaultValue={scale?.version.structureVersionId === structure.id ? scale.version.values.map(value =>
            profile ? value.testScore : value.schoolMark).join('\n') : ''} />
      </Field>
      <Feedback message={action.error} />
      <div><button className="edu-primary" disabled={action.busy}>Сохранить шкалу</button></div>
    </form>
  </Modal>;
}

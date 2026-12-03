'use client';

import Link from 'next/link';
import { useRef, useState, type FormEvent } from 'react';
import type { Profile } from '../api';
import { request, useAction, useResource } from '../education/client';
import { Actions, Feedback, Field, Loading, Modal } from '../education/controls';

export type IdentityPage<T> = { content: T[]; page: number; totalPages: number; first: boolean; last: boolean };
type StudentRequest = Pick<Profile, 'firstName' | 'surname' | 'patronymic' | 'grade'> & {
  id: number; status: 'PENDING' | 'APPROVED' | 'REJECTED';
};
type Credentials = { login: string; password: string };
const statusNames: Record<StudentRequest['status'], string> = { PENDING: 'На рассмотрении', APPROVED: 'Одобрена', REJECTED: 'Отклонена' };
const policyVersion = process.env.NEXT_PUBLIC_POLICY_VERSION || 'draft';

export function fullName(person: Pick<Profile, 'firstName' | 'surname' | 'patronymic'>) {
  return [person.surname, person.firstName, person.patronymic].filter(Boolean).join(' ');
}

export function IdentityPager<T>({ data, select }: { data?: IdentityPage<T>; select: (page: number) => void }) {
  if (!data || data.totalPages <= 1) return null;
  return <div className="edu-inline edu-pagination">
    <button className="edu-button" disabled={data.first} onClick={() => select(data.page - 1)}>Назад</button>
    <span className="edu-muted">{data.page + 1} из {data.totalPages}</span>
    <button className="edu-button" disabled={data.last} onClick={() => select(data.page + 1)}>Далее</button>
  </div>;
}

export function ParentStudents() {
  const students = useResource<Profile[]>('/api/v1/students/my');
  const [student, setStudent] = useState<Profile>();
  const [showForm, setShowForm] = useState(false);
  const [page, setPage] = useState(0);
  const activity = useResource<IdentityPage<StudentRequest>>(`/api/v1/student-requests/my?page=${page}`);
  return <>
    <section className="edu-panel">
      <div className="edu-section-bar"><h2>Мои ученики</h2>
        <button className="edu-primary" onClick={() => setShowForm(true)}>Подать заявку</button></div>
      <Feedback message={students.error} />
      {students.loading && <Loading />}
      {students.data?.length === 0 && <p className="edu-muted">После одобрения заявки здесь появится аккаунт ученика.</p>}
      {students.data?.map(child => <div key={child.id} className="edu-row">
        <div className="edu-grow"><strong>{fullName(child) || child.login}</strong>
          {child.grade != null && <small className="edu-muted"> · {child.grade || 'Подготовительный'} класс</small>}</div>
        <button className="edu-button" onClick={() => setStudent(child)}>Открыть профиль</button>
      </div>)}
    </section>
    <section className="edu-panel">
      <h2>Мои заявки</h2>
      <Feedback message={activity.error} />
      {activity.loading && <Loading />}
      {activity.data?.content.length === 0 && <p className="edu-muted">Заявок пока нет.</p>}
      {activity.data?.content.map(item => <div key={item.id} className="edu-row">
        <strong className="edu-grow">{fullName(item)}</strong><span>{statusNames[item.status]}</span>
      </div>)}
      <IdentityPager data={activity.data} select={setPage} />
    </section>
    {showForm && <StudentForm close={() => setShowForm(false)} saved={() => { setPage(0); activity.reload(); }} />}
    {student && <StudentProfile key={student.id} student={student} close={() => setStudent(undefined)} />}
  </>;
}

function StudentForm({ close, saved }: { close: () => void; saved: () => void }) {
  const action = useAction();
  const key = useRef<string>(undefined);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = (field: string) => String(form.get(field) || '').trim();
    void action.run(async () => {
      key.current ??= crypto.randomUUID();
      await request('/api/v1/student-requests', 'POST', {
        firstName: name('firstName'), surname: name('surname'), patronymic: name('patronymic'),
        grade: Number(name('grade')), policyVersion,
      }, undefined, key.current);
      saved();
      close();
    });
  }
  return <Modal title="Заявка на ученика" close={close}><form className="edu-form-stack" onSubmit={submit} onChange={() => { key.current = undefined; }}>
    <Field label="Имя"><input name="firstName" required maxLength={255} /></Field>
    <Field label="Фамилия"><input name="surname" required maxLength={255} /></Field>
    <Field label="Отчество"><input name="patronymic" maxLength={255} /></Field>
    <Field label="Класс"><input type="number" name="grade" required min={0} max={11} /></Field>
    <label className="edu-inline"><input type="checkbox" required />Согласен на обработку данных ученика</label>
    <Link className="text-link" href={process.env.NEXT_PUBLIC_PRIVACY_URL || '/privacy'}>Политика конфиденциальности</Link>
    <Feedback message={action.error} />
    <Actions><button className="edu-primary" disabled={action.busy}>Отправить заявку</button></Actions>
  </form></Modal>;
}

function StudentProfile({ student, close }: { student: Profile; close: () => void }) {
  const detail = useResource<Profile>(`/api/v1/students/${student.id}`);
  const action = useAction();
  const [credentials, setCredentials] = useState<Credentials>();
  return <Modal title={fullName(student) || student.login} close={close}>
    <Feedback message={detail.error || action.error} />
    {detail.loading && <Loading />}
    {detail.data && <p>{detail.data.grade != null ? `Класс: ${detail.data.grade || 'подготовительный'}` : 'Класс не указан'}</p>}
    {credentials && <dl className="edu-key-values"><dt>Логин</dt><dd>{credentials.login}</dd><dt>Пароль</dt><dd><code>{credentials.password}</code></dd></dl>}
    <Actions><button className="edu-button" disabled={action.busy} onClick={() => {
      if (credentials) setCredentials(undefined);
      else void action.run(async () => setCredentials(await request<Credentials>(`/api/v1/students/${student.id}/credentials`)));
    }}>{credentials ? 'Скрыть данные для входа' : 'Показать данные для входа'}</button></Actions>
  </Modal>;
}

export function StudentRequests() {
  const [page, setPage] = useState(0);
  const [decision, setDecision] = useState<{ item: StudentRequest; approve: boolean }>();
  const pending = useResource<IdentityPage<StudentRequest>>(`/api/v1/student-requests?page=${page}`);
  const action = useAction();
  return <section className="edu-panel">
    <h2>Заявки на учеников</h2>
    <Feedback message={pending.error} />
    {pending.loading && <Loading />}
    {pending.data?.content.length === 0 && <p className="edu-muted">На рассмотрении нет заявок.</p>}
    {pending.data?.content.map(item => <div key={item.id} className="edu-row">
      <div className="edu-grow"><strong>{fullName(item)}</strong>
        {item.grade != null && <small className="edu-muted"> · {item.grade || 'Подготовительный'} класс</small>}</div>
      <button className="edu-button" onClick={() => setDecision({ item, approve: true })}>Одобрить</button>
      <button className="edu-button" onClick={() => setDecision({ item, approve: false })}>Отклонить</button>
    </div>)}
    <IdentityPager data={pending.data} select={setPage} />
    {decision && <Modal title={decision.approve ? 'Одобрить заявку?' : 'Отклонить заявку?'} close={() => setDecision(undefined)}>
      <p>{fullName(decision.item)}</p><Feedback message={action.error} />
      <Actions><button className={decision.approve ? 'edu-primary' : 'edu-destructive'} disabled={action.busy}
        onClick={() => void action.run(async () => {
          await request(`/api/v1/student-requests/${decision.item.id}/${decision.approve ? 'approve' : 'reject'}`, 'POST');
          setDecision(undefined);
          if (pending.data?.content.length === 1 && page > 0) setPage(page - 1);
          else pending.reload();
        })}>{decision.approve ? 'Одобрить' : 'Отклонить'}</button></Actions>
    </Modal>}
  </section>;
}

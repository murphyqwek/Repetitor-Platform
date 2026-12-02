'use client';

import { useRef, useState, type FormEvent } from 'react';
import type { Profile } from '../api';
import { request, useAction, useResource } from '../education/client';
import { Actions, Feedback, Field, Loading, Modal } from '../education/controls';
import { fullName, IdentityPager, type IdentityPage } from './Students';

type Invitation = { id: number; createdAt: string; expiresAt: string };
const timestamp = new Intl.DateTimeFormat('ru-RU', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Europe/Moscow' });

export function Invitations({ kind }: { kind: 'parents' | 'teacher' }) {
  const [page, setPage] = useState(0);
  const [code, setCode] = useState('');
  const [revoke, setRevoke] = useState<Invitation>();
  const key = useRef<string>(undefined);
  const root = `/api/v1/invitations/${kind}`;
  const list = useResource<IdentityPage<Invitation>>(`${root}?page=${page}`);
  const create = useAction();
  const removal = useAction();
  function generate() {
    void create.run(async () => {
      key.current ??= crypto.randomUUID();
      const generated = await request<string>(root, 'POST', undefined, undefined, key.current);
      setCode(kind === 'teacher' ? new URL(`/register/teacher/${encodeURIComponent(generated)}`, window.location.origin).href : generated);
      key.current = undefined;
      setPage(0);
      list.reload();
    });
  }
  return <section className="edu-panel">
    <div className="edu-section-bar"><h2>{kind === 'parents' ? 'Приглашения родителей' : 'Приглашения преподавателей'}</h2>
      <button className="edu-primary" disabled={create.busy} onClick={generate}>Создать приглашение</button></div>
    <Feedback message={list.error || create.error} />
    {code && <Field label={kind === 'parents' ? 'Код приглашения' : 'Ссылка для регистрации'}>
      <input value={code} readOnly onFocus={event => event.currentTarget.select()} />
    </Field>}
    {list.loading && <Loading />}
    {list.data?.content.length === 0 && <p className="edu-muted">Приглашений пока нет.</p>}
    {list.data?.content.map(item => {
      const expired = Date.parse(item.expiresAt) <= Date.now();
      return <div key={item.id} className="edu-row">
        <div className="edu-grow"><strong>Приглашение №{item.id}</strong>
          <div className="edu-muted">Создано {timestamp.format(new Date(item.createdAt))} · {expired ? 'Истекло' : 'Действует до'} {timestamp.format(new Date(item.expiresAt))} МСК</div></div>
        {!expired && <button className="edu-button" onClick={() => setRevoke(item)}>Отозвать</button>}
      </div>;
    })}
    <IdentityPager data={list.data} select={setPage} />
    {revoke && <Modal title="Отозвать приглашение?" close={() => setRevoke(undefined)}>
      <p>Приглашение №{revoke.id} станет недействительным.</p><Feedback message={removal.error} />
      <Actions><button className="edu-destructive" disabled={removal.busy} onClick={() => void removal.run(async () => {
        await request(`${root}/${revoke.id}/revoke`, 'POST');
        setCode('');
        setRevoke(undefined);
        list.reload();
      })}>Отозвать</button></Actions>
    </Modal>}
  </section>;
}

type Person = Pick<Profile, 'id' | 'firstName' | 'surname' | 'patronymic' | 'roles' | 'blocked' | 'grade'>;
type Entry = Person & { parents: Pick<Person, 'firstName' | 'surname' | 'patronymic'>[] };
type Result = { content: Entry[]; nextCursor: string | null };

export function Directory({ admin, actorId }: { admin: boolean; actorId: string }) {
  const [filter, setFilter] = useState<{ type: string; name: string }>();
  const [cursor, setCursor] = useState<string>();
  const [active, setActive] = useState<string>();
  const [confirm, setConfirm] = useState(false);
  const action = useAction();
  const result = useResource<Result>(filter ? `/api/v1/directory/users?${new URLSearchParams({
    type: filter.type, fio: filter.name, ...(cursor && { cursor }),
  })}` : null);
  const person = useResource<Person>(active ? `/api/v1/directory/users/${encodeURIComponent(active)}` : null);
  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = String(form.get('name') || '').trim();
    if (name) { setCursor(undefined); setFilter({ type: String(form.get('type')), name }); }
  }
  return <section className="edu-panel">
    <h2>Справочник пользователей</h2>
    <form className="edu-form-bar" onSubmit={search}>
      <Field label="Кого найти"><select name="type"><option value="STUDENT">Ученика</option><option value="PARENT">Родителя</option></select></Field>
      <Field label="Фамилия, имя или отчество"><input name="name" required maxLength={255} /></Field>
      <button className="edu-button">Найти</button>
    </form>
    {admin && <form className="edu-form-bar" onSubmit={event => {
      event.preventDefault();
      const id = String(new FormData(event.currentTarget).get('id') || '').trim();
      if (id) setActive(id);
    }}>
      <Field label="ID пользователя"><input name="id" required placeholder="UUID" pattern="[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}" /></Field>
      <button className="edu-button">Открыть по ID</button>
    </form>}
    <Feedback message={result.error} />
    {result.loading && <Loading />}
    {result.data?.content.length === 0 && <p className="edu-muted">Никого не нашли.</p>}
    {result.data?.content.map(item => <div key={item.id} className="edu-row">
      <div className="edu-grow"><strong>{fullName(item) || item.id}</strong>
        {item.parents.length > 0 && <div className="edu-muted">Родители: {item.parents.map(fullName).join(', ')}</div>}</div>
      <span className="edu-muted">{item.blocked ? 'Заблокирован' : item.grade != null ? `${item.grade || 'Подготовительный'} класс` : ''}</span>
      <button className="edu-button" onClick={() => setActive(item.id)}>Открыть</button>
    </div>)}
    {(cursor || result.data?.nextCursor) && <div className="edu-inline edu-pagination">
      {cursor && <button className="edu-button" onClick={() => setCursor(undefined)}>К началу</button>}
      {result.data?.nextCursor && <button className="edu-button" onClick={() => setCursor(result.data?.nextCursor ?? undefined)}>Далее</button>}
    </div>}
    {active && <Modal title={person.data ? fullName(person.data) || 'Пользователь' : 'Пользователь'} close={() => {
      setConfirm(false);
      setActive(undefined);
    }}>
      <Feedback message={person.error || action.error} />
      {person.loading && <Loading />}
      {person.data && <><dl className="edu-key-values"><dt>ID</dt><dd><code>{person.data.id}</code></dd>
        <dt>Статус</dt><dd>{person.data.blocked ? 'Заблокирован' : 'Активен'}</dd></dl>
        {admin && person.data.id !== actorId && <Actions>{confirm
          ? <button className="edu-destructive" disabled={action.busy} onClick={() => void action.run(async () => {
            await request(`/api/v1/admin/users/${active}/status`, 'PATCH', { blocked: !person.data?.blocked });
            setConfirm(false);
            person.reload();
            result.reload();
          })}>Подтвердить</button>
          : <button className="edu-button" onClick={() => setConfirm(true)}>{person.data.blocked ? 'Разблокировать' : 'Заблокировать'}</button>}</Actions>}
      </>}
    </Modal>}
  </section>;
}

'use client';

import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, MessageSquare, Plus, Send } from 'lucide-react';
import type { Profile } from '../api';
import { fullName } from '../account/Students';
import { clock, displayDay, request, useAction, useResource } from './client';
import { Empty, Feedback, Field, Loading, Modal } from './controls';

type Person = Pick<Profile, 'id' | 'firstName' | 'surname' | 'patronymic'>;
type Student = Person & { parents: Person[]; blocked: boolean; grade: number | null };
type Chat = { id: string; teacherId: string; teacherName: string; studentId: string; studentName: string; parentId: string; parentName: string };
type Message = { id: number; authorId: string; text: string; createdAt: string };
const root = '/family-chats';

function participants(chat: Chat) {
  return [
    { id: chat.teacherId, name: chat.teacherName, role: 'Преподаватель' },
    { id: chat.studentId, name: chat.studentName, role: 'Ученик' },
    { id: chat.parentId, name: chat.parentName, role: 'Родитель' },
  ];
}

export function FamilyChats({ user }: { user: Profile }) {
  const [active, setActive] = useState<Chat>();
  const [creating, setCreating] = useState(false);
  const list = useResource<Chat[]>(active ? null : root);
  useEffect(() => {
    if (active) return;
    const timer = setInterval(list.reload, 15000);
    return () => clearInterval(timer);
  }, [active, list.reload]);

  if (active) return <>
    <button className="edu-back" onClick={() => setActive(undefined)}><ArrowLeft />Все чаты</button>
    <Conversation chat={active} user={user} />
  </>;

  return <>
    <header className="edu-heading"><h1>Семейные чаты</h1>
      {user.roles.includes('TEACHER') && <button className="edu-primary" onClick={() => setCreating(true)}><Plus />Создать чат</button>}
    </header>
    <Feedback message={list.error} />
    {list.loading && <Loading />}
    {list.data?.length === 0 && <Empty icon={<MessageSquare />} title="Чатов пока нет">
      В семейном чате общаются преподаватель, ученик и его родитель.
    </Empty>}
    {list.data?.map(chat => <div key={chat.id} className="edu-row">
      <MessageSquare />
      <button className="edu-row-title edu-grow" onClick={() => setActive(chat)}>
        {participants(chat).filter(person => person.id !== user.id).map(person =>
          <span key={person.id}>{person.role} · {person.name}<br /></span>)}
      </button>
    </div>)}
    {creating && <NewChat close={() => setCreating(false)} open={chat => { setCreating(false); setActive(chat); }} />}
  </>;
}

function NewChat({ close, open }: { close: () => void; open: (chat: Chat) => void }) {
  const [name, setName] = useState('');
  const [cursor, setCursor] = useState('');
  const params = new URLSearchParams({ type: 'STUDENT', fio: name.trim(), ...(cursor && { cursor }) });
  const result = useResource<{ content: Student[]; nextCursor: string | null }>(
    name.trim() ? '/api/v1/directory/users?' + params : null);
  const create = useAction();
  return <Modal title="Новый семейный чат" close={close}>
    <Field label="ФИО ученика"><input autoFocus type="search" maxLength={255} value={name}
      placeholder="Фамилия, имя или отчество" onChange={event => { setName(event.target.value); setCursor(''); }} /></Field>
    <Feedback message={create.error || result.error} />
    {result.loading && <Loading />}
    {result.data?.content.length === 0 && <p>Ученики не найдены.</p>}
    {result.data?.content.map(student => <div className="edu-form-stack" key={student.id}>
      <strong>{fullName(student)}{student.grade != null && ' · ' + (student.grade || 'Подготовительный') + ' класс'}</strong>
      {student.blocked ? <small>Аккаунт заблокирован</small> : !student.parents.length ? <small>Родитель не привязан</small> :
        student.parents.map(parent => <button key={parent.id} className="edu-button" disabled={create.busy}
          onClick={() => void create.run(async () => open(await request<Chat>(root, 'POST', {
            studentId: student.id, parentId: parent.id,
          })))}>Открыть чат втроём · Родитель {fullName(parent)}</button>)}
    </div>)}
    <div className="edu-inline">
      {cursor && <button className="edu-button" onClick={() => setCursor('')}>К началу</button>}
      {result.data?.nextCursor && <button className="edu-button" onClick={() => setCursor(result.data?.nextCursor || '')}>Далее</button>}
    </div>
  </Modal>;
}

function Conversation({ chat, user }: { chat: Chat; user: Profile }) {
  const path = root + '/' + chat.id + '/messages';
  const recent = useResource<Message[]>(path);
  const [messages, setMessages] = useState<Message[]>([]);
  const [more, setMore] = useState(false);
  const [text, setText] = useState('');
  const clientId = useRef<string>(undefined);
  const scroll = useRef<HTMLDivElement>(null);
  const send = useAction();
  const older = useAction();
  const people = participants(chat);

  useEffect(() => {
    const timer = setInterval(recent.reload, 4000);
    return () => clearInterval(timer);
  }, [recent.reload]);

  useEffect(() => {
    const page = recent.data;
    if (!page) return;
    if (!page.length) return;
    const oldest = page[page.length - 1].id;
    const latest = messages.at(-1)?.id;
    // A background tab may miss an entire page. Keep older messages reachable through the cursor.
    if (!latest || (page.length === 50 && oldest > latest)) {
      setMore(page.length === 50);
      setMessages([...page].reverse());
    } else if (page[0].id > latest) {
      setMessages(previous => [...previous, ...page.filter(message => message.id > latest).reverse()]);
    }
  }, [recent.data, messages]);

  const last = messages.at(-1)?.id;
  useEffect(() => {
    if (scroll.current) scroll.current.scrollTop = scroll.current.scrollHeight;
  }, [last]);

  return <section className="edu-chat">
    <div className="edu-section-bar"><h2>Семейный чат</h2></div>
    <div className="edu-section-bar">{people.map(person => <small key={person.id}>{person.role} · {person.name}</small>)}</div>
    <Feedback message={recent.error || older.error || send.error} />
    <div ref={scroll} className="edu-chat-messages" role="log">
      {recent.loading && <Loading />}
      {recent.data && !messages.length && <p className="edu-muted">Сообщений пока нет.</p>}
      {more && <button className="edu-button" disabled={older.busy} onClick={() => void older.run(async () => {
        const page = await request<Message[]>(path + '?before=' + messages[0].id);
        setMore(page.length === 50);
        setMessages(current => [...page.reverse(), ...current]);
      })}>Показать предыдущие сообщения</button>}
      {messages.map(message => <div className="edu-message" key={message.id} data-own={message.authorId === user.id || undefined}>
        <div className="edu-message-meta"><strong>{people.find(person => person.id === message.authorId)?.name}</strong>
          <time dateTime={message.createdAt}>{displayDay(message.createdAt)} · {clock(message.createdAt)}</time></div>
        <p>{message.text}</p>
      </div>)}
    </div>
    <form className="edu-compose" onSubmit={event => {
      event.preventDefault();
      if (!text.trim() || send.busy) return;
      void send.run(async () => {
        clientId.current ??= crypto.randomUUID();
        await request(path, 'POST', { text: text.trim(), clientId: clientId.current });
        clientId.current = undefined;
        setText('');
        recent.reload();
      });
    }}>
      <div className="edu-compose-row">
        <textarea aria-label="Сообщение" placeholder="Напишите сообщение…" rows={2} maxLength={4000} value={text}
          disabled={send.busy} onChange={event => { clientId.current = undefined; setText(event.target.value); }}
          onKeyDown={event => {
            if (event.key !== 'Enter' || event.shiftKey || event.nativeEvent.isComposing) return;
            event.preventDefault();
            if (!event.repeat) event.currentTarget.form?.requestSubmit();
          }} />
        <button className="edu-primary" aria-label="Отправить сообщение" disabled={!text.trim() || send.busy}><Send /><span>Отправить</span></button>
      </div>
    </form>
  </section>;
}

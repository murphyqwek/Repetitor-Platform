'use client';

import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Download, MessageSquare, Paperclip, Send, Trash2, X } from 'lucide-react';
import type { Profile } from '../api';
import { Actions, Empty, Feedback, Loading, Modal } from './controls';
import { type Course, type ChatHistory, type ChatMessage, EducationError, bytes, clock, describe, download, request, useAction } from './client';

type Upload = { attachmentId: string; fileName: string; contentType: string; sizeBytes: number };
type Command = { clientMessageId: string; text: string | null; attachmentIds: string[]; mode: Course['chatMode'] };
type ChatEvent = { type: 'MESSAGE_CREATED'; message: ChatMessage } | { type: 'MESSAGE_DELETED'; messageId: string };
const fileTypes = '.jpg,.jpeg,.png,.webp,.pdf,.docx,.xlsx,.txt';

function update(messages: ChatMessage[], event: ChatEvent) {
  return event.type === 'MESSAGE_DELETED' ? messages.filter(message => message.id !== event.messageId) :
    [...messages.filter(message => message.id !== event.message.id), event.message];
}

export function Chat({ course, user, manage }: { course: Course; user: Profile; manage: boolean }) {
  const path = `/courses/${course.id}/chat`;
  const stream = `/education-api/chat/${course.id}`;
  const [mode, setMode] = useState<Course['chatMode']>('NORMAL');
  const announcements = mode === 'ANNOUNCEMENTS';
  const historyPath = `${path}/messages?mode=${mode}`;
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [connected, setConnected] = useState(false);
  const [canSendMessages, setCanSendMessages] = useState<boolean>();
  const [historyError, setHistoryError] = useState('');
  const [text, setText] = useState('');
  const [files, setFiles] = useState<Upload[]>([]);
  const [remove, setRemove] = useState<ChatMessage>();
  const [sync, setSync] = useState(0);
  const pending = useRef<Command | null>(null);
  const historyVersion = useRef(0);
  const tombstones = useRef(new Set<string>());
  const viewport = useRef<HTMLDivElement>(null);
  const picker = useRef<HTMLInputElement>(null);
  const send = useAction();
  const upload = useAction();
  const older = useAction();
  const moderation = useAction();
  const canWrite = manage || (!announcements && canSendMessages === true);

  useEffect(() => {
    let current = true;
    let buffer: ChatEvent[] | undefined;
    const abort = new AbortController();
    const source = new EventSource(stream);

    async function latest() {
      const version = ++historyVersion.current;
      buffer = [];
      try {
        const page = await request<ChatHistory>(historyPath, 'GET', undefined, abort.signal);
        if (!current || version !== historyVersion.current) return;
        setCanSendMessages(page.canSendMessages);
        setMessages((buffer || []).reduce(update, page.messages).filter(message => !tombstones.current.has(message.id)));
        setCursor(page.nextCursor);
        setHistoryError('');
        buffer = undefined;
        requestAnimationFrame(() => viewport.current?.scrollTo(0, viewport.current.scrollHeight));
      } catch (failure) {
        if (current && version === historyVersion.current) {
          setHistoryError(describe(failure));
          buffer = undefined;
        }
      } finally {
        if (current && version === historyVersion.current) setLoading(false);
      }
    }
    source.onopen = () => {
      setConnected(true);
      void latest();
    };
    source.onerror = () => setConnected(false);
    source.onmessage = message => {
      const event = JSON.parse(message.data) as ChatEvent;
      if (event.type === 'MESSAGE_DELETED') tombstones.current.add(event.messageId);
      if (event.type === 'MESSAGE_CREATED'
          && (event.message.announcement !== announcements || tombstones.current.has(event.message.id))) return;
      if (buffer) buffer.push(event);
      else {
        const node = viewport.current;
        const atBottom = node && node.scrollHeight - node.scrollTop - node.clientHeight < 100;
        setMessages(values => update(values, event));
        if (atBottom) requestAnimationFrame(() => node.scrollTo(0, node.scrollHeight));
      }
    };
    void latest();
    return () => { current = false; historyVersion.current++; abort.abort(); source.close(); };
  }, [announcements, historyPath, stream, sync]);

  function loadOlder() {
    if (!cursor) return;
    const version = historyVersion.current;
    void older.run(async () => {
      let page: ChatHistory;
      try {
        page = await request<ChatHistory>(`${historyPath}&before=${encodeURIComponent(cursor)}`);
      } catch (failure) {
        if (version === historyVersion.current) throw failure;
        return;
      }
      if (version !== historyVersion.current) return;
      const view = viewport.current;
      const previousHeight = view?.scrollHeight || 0;
      setMessages(current => [...current, ...page.messages.filter(message => !tombstones.current.has(message.id) && !current.some(item => item.id === message.id))]);
      setCursor(page.nextCursor);
      if (view) requestAnimationFrame(() => { view.scrollTop += view.scrollHeight - previousHeight; });
    });
  }

  async function write<T>(writePath: string, value: unknown) {
    try {
      return await request<T>(writePath, 'POST', value);
    } catch (failure) {
      if (!manage && failure instanceof EducationError && failure.code === 'CHAT_SEND_FORBIDDEN') {
        historyVersion.current++;
        pending.current = null;
        setCanSendMessages(false);
        setSync(version => version + 1);
      }
      throw failure;
    }
  }

  function addFiles(selected: FileList | null) {
    if (!canWrite || !selected?.length) return;
    pending.current = null;
    void upload.run(async () => {
      if (selected.length + files.length > 5) throw new Error('К одному сообщению можно прикрепить до пяти файлов.');
      if (Array.from(selected).some(file => file.size > 20000000)) throw new Error('Каждый файл должен быть не больше 20 МБ.');
      if (Array.from(selected).reduce((sum, file) => sum + file.size, files.reduce((sum, file) => sum + file.sizeBytes, 0)) > 50000000) {
        throw new Error('Общий размер вложений должен быть не больше 50 МБ.');
      }
      for (const file of Array.from(selected)) {
        const form = new FormData();
        form.set('file', file);
        const result = await write<Upload>(`${path}/attachments?mode=${mode}`, form);
        setFiles(current => [...current, result]);
      }
    }).finally(() => { if (picker.current) picker.current.value = ''; });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (send.busy || upload.busy || !canWrite || (!text.trim() && !files.length)) return;
    const command = pending.current ?? {
      clientMessageId: crypto.randomUUID(), text: text.trim() || null, attachmentIds: files.map(file => file.attachmentId), mode,
    };
    pending.current = command;
    void send.run(async () => {
      await write<{ messageId: string }>(stream, command);
      pending.current = null;
      setText('');
      setFiles([]);
      if (!connected) setSync(value => value + 1);
    });
  }

  const sorted = messages.filter(message => message.announcement === announcements)
    .sort((a, b) => Date.parse(a.createdAt) - Date.parse(b.createdAt) || a.id.localeCompare(b.id));
  return <div className="edu-chat">
    <div className="edu-section-bar"><h2>{announcements ? 'Объявления курса' : 'Чат курса'}</h2>
      <label className="edu-chat-mode"><span>Режим чата</span><select value={mode} disabled={send.busy || upload.busy} onChange={event => {
        historyVersion.current++;
        pending.current = null;
        setCursor(null);
        setHistoryError('');
        setLoading(true);
        setConnected(false);
        setMode(event.currentTarget.value as Course['chatMode']);
      }}><option value="NORMAL">Общий чат</option><option value="ANNOUNCEMENTS">Только объявления</option></select></label>
    </div>
    <Feedback message={historyError || older.error || moderation.error} />
    <div className="edu-chat-messages" ref={viewport} aria-label={announcements ? 'Объявления курса' : 'Сообщения курса'}>
      {cursor && <button className="edu-button edu-more" disabled={older.busy} onClick={loadOlder}>Более ранние записи</button>}
      {loading && <Loading />}
      {!loading && !historyError && !sorted.length && <Empty icon={<MessageSquare />} title={announcements ? 'Объявлений пока нет' : 'Сообщений пока нет'} />}
      {sorted.map(message => <div key={message.id} className="edu-message" data-own={message.author.id === user.id || undefined}>
        <div className="edu-message-meta"><strong>{message.author.id === user.id ? 'Вы' : message.author.displayName}</strong><small>{clock(message.createdAt)}</small>
          {manage && (user.roles.includes('ADMIN') || message.author.role === 'STUDENT' || message.author.id === user.id) &&
            <button className="edu-icon" aria-label="Удалить сообщение" title="Удалить сообщение" onClick={() => setRemove(message)}><Trash2 /></button>}
        </div>
        {message.text && <p>{message.text}</p>}
        {message.attachments.map(file => <a className="edu-message-file" key={file.id} href={download(file.downloadUrl)}><Download />
          <span>{file.fileName}<small>{bytes(file.sizeBytes)}</small></span></a>)}
      </div>)}
    </div>
    {canWrite ? <form className="edu-compose" onSubmit={submit}>
      {files.length > 0 && <div className="edu-chips">{files.map(file => <span key={file.attachmentId}>{file.fileName}
        <button type="button" className="edu-icon" aria-label={`Убрать ${file.fileName}`} disabled={send.busy} onClick={() => {
          pending.current = null; setFiles(current => current.filter(item => item.attachmentId !== file.attachmentId));
        }}><X /></button></span>)}</div>}
      <Feedback message={send.error || upload.error} />
      <div className="edu-compose-row">
        <input ref={picker} type="file" multiple accept={fileTypes} hidden onChange={event => addFiles(event.target.files)} />
        <button type="button" className="edu-icon" aria-label="Прикрепить файл" title="Прикрепить файл" disabled={upload.busy || send.busy || files.length >= 5}
          onClick={() => picker.current?.click()}><Paperclip /></button>
        <textarea aria-label={announcements ? 'Объявление' : 'Сообщение'}
          placeholder={announcements ? 'Напишите объявление…' : 'Напишите сообщение…'} rows={2} maxLength={4000} value={text} disabled={send.busy}
          onChange={event => { pending.current = null; setText(event.target.value); }}
          onKeyDown={event => {
            if (event.key !== 'Enter' || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey || event.nativeEvent.isComposing) return;
            event.preventDefault();
            if (!event.repeat) event.currentTarget.form?.requestSubmit();
          }} />
        <button className="edu-primary" aria-label={announcements ? 'Опубликовать объявление' : 'Отправить сообщение'}
          disabled={send.busy || upload.busy || (!text.trim() && !files.length)}><Send /><span>{announcements ? 'Опубликовать' : 'Отправить'}</span></button>
      </div>
      {upload.busy && <small className="edu-muted" role="status">Загрузка вложений…</small>}
    </form> : canSendMessages === false ?
      <p className="edu-compose edu-muted edu-chat-restriction" role="status">
        {user.roles.includes('STUDENT') ? 'Вам ограничили возможность писать в этом чате' : 'Чат доступен только для чтения'}
      </p>
      : announcements && <p className="edu-compose edu-muted">Объявления публикует преподаватель.</p>}
    {remove && <Modal title="Удалить сообщение?" close={() => setRemove(undefined)}>
      <p>Сообщение и его вложения пропадут из чата.</p><Feedback message={moderation.error} />
      <Actions><button className="edu-button" onClick={() => setRemove(undefined)}>Отмена</button>
        <button className="edu-destructive" disabled={moderation.busy} onClick={() => void moderation.run(async () => {
          await request(`${path}/messages/${remove.id}`, 'DELETE');
          tombstones.current.add(remove.id);
          setMessages(values => values.filter(message => message.id !== remove.id));
          setRemove(undefined);
        })}>Удалить сообщение</button></Actions>
    </Modal>}
  </div>;
}

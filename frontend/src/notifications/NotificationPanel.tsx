'use client';

import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Feedback, Field, Loading } from '../education/controls';
import { clock } from '../education/client';
import { NotificationError, notificationErrorMessage, notifications, type Channel, type Channels, type TelegramRequest } from './client';

const telegramLink = /^https:\/\/t\.me\/[A-Za-z0-9_]{5,32}$/;

function useRemainingSeconds(deadline: string | null | undefined) {
  const [now, setNow] = useState(Date.now);
  const end = deadline ? Date.parse(deadline) : 0;
  useEffect(() => {
    if (!end) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    function tick() {
      const current = Date.now();
      setNow(current);
      if (current < end) timer = setTimeout(tick, Math.min(1000, end - current));
    }
    tick();
    return () => clearTimeout(timer);
  }, [end]);
  return end ? Math.max(0, Math.ceil((end - now) / 1000)) : 0;
}

function waitLabel(seconds: number) {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

function ChannelToggle({ enabled, busy, onToggle }: { enabled: boolean; busy: boolean; onToggle: () => void }) {
  return <div className="edu-form-stack">
    <span role="status">{enabled ? 'Уведомления включены' : 'Уведомления выключены'}</span>
    <div><button type="button" className="edu-button" disabled={busy} onClick={onToggle}>
      {enabled ? 'Выключить уведомления' : 'Включить уведомления'}
    </button></div>
  </div>;
}

export function NotificationPanel() {
  const [channels, setChannels] = useState<Channels>();
  const [refreshing, setRefreshing] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [busy, setBusy] = useState<Partial<Record<Channel, boolean>>>({});
  const [errors, setErrors] = useState<Partial<Record<Channel, string>>>({});
  const [mailQueued, setMailQueued] = useState(false);
  const [telegramRequest, setTelegramRequest] = useState<TelegramRequest>();
  const [copyState, setCopyState] = useState<{ code: string; ok: boolean }>();
  const reading = useRef<AbortController | null>(null);
  const writing = useRef(new Set<Channel>());
  const cooldown = useRemainingSeconds(channels?.email.nextRequestAt);
  const emailRemaining = useRemainingSeconds(channels?.email.expiresAt);
  const telegramRemaining = useRemainingSeconds(channels?.telegram.expiresAt);

  const reload = useCallback(async () => {
    if (writing.current.size) return;
    reading.current?.abort();
    const controller = new AbortController();
    reading.current = controller;
    setRefreshing(true);
    setLoadError('');
    try {
      const current = await notifications.channels(controller.signal);
      if (controller.signal.aborted) return;
      setChannels(current);
      setTelegramRequest(saved => current.telegram.bindingStatus === 'PENDING' && current.telegram.expiresAt === saved?.expiresAt
        ? saved : undefined);
      if (current.email.bindingStatus !== 'PENDING') setMailQueued(false);
    } catch (error) {
      if (!controller.signal.aborted) setLoadError(notificationErrorMessage(error));
    } finally {
      if (reading.current === controller) {
        reading.current = null;
        if (!controller.signal.aborted) setRefreshing(false);
      }
    }
  }, []);

  useEffect(() => {
    const refocus = () => { void reload(); };
    refocus();
    window.addEventListener('focus', refocus);
    return () => {
      window.removeEventListener('focus', refocus);
      reading.current?.abort();
    };
  }, [reload]);

  async function change<K extends Channel>(channel: K, update: () => Promise<Channels[K]>) {
    if (writing.current.has(channel)) return;
    writing.current.add(channel);
    reading.current?.abort();
    setRefreshing(false);
    setBusy(current => ({ ...current, [channel]: true }));
    setErrors(current => ({ ...current, [channel]: '' }));
    let outdated = false;
    try {
      const updated = await update();
      setChannels(current => current ? { ...current, [channel]: updated } : current);
    } catch (error) {
      if (channel === 'email' && error instanceof NotificationError && error.code === 'EMAIL_BINDING_COOLDOWN' && error.nextRequestAt) {
        const nextRequestAt = error.nextRequestAt;
        setChannels(current => current ? { ...current, email: { ...current.email, nextRequestAt } } : current);
      }
      outdated = error instanceof NotificationError && ['CHANNEL_ALREADY_BOUND', 'CHANNEL_NOT_BOUND'].includes(error.code ?? '');
      setErrors(current => ({ ...current, [channel]: notificationErrorMessage(error) }));
    } finally {
      writing.current.delete(channel);
      setBusy(current => ({ ...current, [channel]: false }));
      if (outdated) void reload();
    }
  }

  if (!channels) return <section className="edu-panel" aria-labelledby="notifications-title">
    <h2 id="notifications-title">Уведомления</h2>
    {refreshing ? <Loading /> : <>
      <Feedback message={loadError} />
      <button type="button" className="edu-button" onClick={() => void reload()}>Повторить загрузку</button>
    </>}
  </section>;

  const { email, telegram } = channels;
  const telegramCode = telegram.bindingStatus === 'PENDING' && telegramRemaining > 0 && telegramRequest
    && telegramRequest.expiresAt === telegram.expiresAt ? telegramRequest.code : undefined;

  function requestEmail(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (cooldown > 0) return;
    const address = String(new FormData(event.currentTarget).get('email') ?? '').trim();
    void change('email', async () => {
      setMailQueued(false);
      const result = await notifications.bindEmail(address);
      setMailQueued(true);
      return { bindingStatus: result.status, enabled: false, expiresAt: result.expiresAt,
        maskedEmail: result.maskedEmail, nextRequestAt: result.nextRequestAt };
    });
  }

  function requestTelegram() {
    void change('telegram', async () => {
      const result = await notifications.bindTelegram();
      setTelegramRequest(result);
      setCopyState(undefined);
      return { bindingStatus: 'PENDING', enabled: false, expiresAt: result.expiresAt, botUrl: result.botUrl };
    });
  }

  async function copyTelegram(code: string) {
    try {
      await navigator.clipboard.writeText(code);
      setCopyState({ code, ok: true });
    } catch {
      setCopyState({ code, ok: false });
    }
  }

  return <section className="edu-panel" aria-labelledby="notifications-title">
    <h2 id="notifications-title">Уведомления</h2>
    <Feedback message={loadError} />
    <div className="edu-notification-channels">
      <section aria-labelledby="notification-email-title">
        <h3 id="notification-email-title">Email</h3>
        {email.maskedEmail && <p>{email.maskedEmail}</p>}
        <Feedback message={errors.email} />
        {email.bindingStatus === 'BOUND' ?
          <ChannelToggle enabled={email.enabled} busy={!!busy.email}
            onToggle={() => void change('email', () => notifications.setEnabled('email', !email.enabled))} />
          : <form className="edu-form-stack" onSubmit={requestEmail}>
            {email.bindingStatus === 'PENDING' && (email.expiresAt && emailRemaining > 0
              ? <span>{mailQueued ? 'Письмо поставлено в очередь.' : 'Ожидает подтверждения.'} Ссылка действует до {clock(email.expiresAt)} МСК.</span>
              : <span>Срок ссылки истёк.</span>)}
            <Field label="Адрес электронной почты">
              <input name="email" type="email" autoComplete="email" maxLength={254} required disabled={busy.email} />
            </Field>
            <div className="edu-inline">
              <button type="submit" className="edu-primary" disabled={!!busy.email || cooldown > 0}>
                {email.bindingStatus === 'PENDING' ? 'Отправить ещё раз' : 'Отправить письмо'}
              </button>
              {cooldown > 0 && <span>Повтор через {waitLabel(cooldown)}</span>}
            </div>
          </form>}
      </section>
      <section aria-labelledby="notification-telegram-title">
        <h3 id="notification-telegram-title">Telegram</h3>
        <Feedback message={errors.telegram} />
        {telegram.bindingStatus === 'BOUND' ?
          <ChannelToggle enabled={telegram.enabled} busy={!!busy.telegram}
            onToggle={() => void change('telegram', () => notifications.setEnabled('telegram', !telegram.enabled))} />
          : <div className="edu-form-stack">
            {telegramCode && <>
              <div className="edu-inline">
                <code className="edu-notification-code" aria-label="Код привязки Telegram">{telegramCode}</code>
                <button type="button" className="edu-button" onClick={() => void copyTelegram(telegramCode)}>Скопировать код</button>
              </div>
              {copyState?.code === telegramCode && (copyState.ok
                ? <span className="edu-success" role="status">Код скопирован.</span>
                : <Feedback message="Не удалось скопировать код. Выделите его и скопируйте вручную." />)}
              <span>Отправьте код боту в личном чате{telegram.expiresAt ? ` до ${clock(telegram.expiresAt)} МСК` : ''}.</span>
            </>}
            {telegram.bindingStatus === 'PENDING' && !telegramCode && <span>Ожидает привязки Telegram.</span>}
            <div className="edu-inline">
              <button type="button" className="edu-primary" disabled={busy.telegram} onClick={requestTelegram}>
                {telegram.bindingStatus === 'PENDING' ? 'Получить новый код' : 'Получить код'}
              </button>
              {telegram.botUrl && telegramLink.test(telegram.botUrl) &&
                <a className="edu-button" href={telegram.botUrl} target="_blank" rel="noopener noreferrer">Открыть бота</a>}
              {telegram.bindingStatus === 'PENDING' && <button type="button" className="edu-button"
                disabled={!!busy.telegram || refreshing} onClick={() => void reload()}>Проверить привязку</button>}
            </div>
          </div>}
      </section>
    </div>
  </section>;
}

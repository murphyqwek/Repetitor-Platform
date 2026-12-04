'use client';

import { api, ApiError, csrfToken } from '../api';

export type Channel = 'email' | 'telegram';
type BindingStatus = 'UNBOUND' | 'PENDING' | 'BOUND';
type ChannelState = { bindingStatus: BindingStatus; enabled: boolean; expiresAt: string | null };
export type EmailState = ChannelState & { maskedEmail: string | null; nextRequestAt: string | null };
export type TelegramState = ChannelState & { botUrl: string | null };
export type Channels = { email: EmailState; telegram: TelegramState };
type EmailRequest = { status: 'PENDING'; expiresAt: string; nextRequestAt: string; maskedEmail: string };
export type TelegramRequest = { code: string; expiresAt: string; botUrl: string };

const apiPath = '/api/v1/notifications';
const messages: Record<string, string> = {
  EMAIL_BINDING_COOLDOWN: 'Повторное письмо можно запросить, когда закончится ожидание.',
  CHANNEL_ALREADY_BOUND: 'Канал уже привязан.',
  CHANNEL_NOT_BOUND: 'Сначала привяжите канал.',
  CONTACT_ALREADY_USED: 'Этот адрес уже привязан к аккаунту.',
  BINDING_UNAVAILABLE: 'Ссылка истекла или была заменена. Запросите новое письмо в профиле.',
  CHANNEL_TEMPORARILY_UNAVAILABLE: 'Этот канал временно недоступен. Попробуйте позже.',
  VALIDATION_ERROR: 'Проверьте введённые данные.',
};

export class NotificationError extends Error {
  constructor(message: string, readonly status: number, readonly code?: string, readonly nextRequestAt?: string) {
    super(message);
  }
}

export function notificationErrorMessage(error: unknown) {
  return error instanceof NotificationError || error instanceof ApiError
    ? error.message : 'Нет связи с сервисом уведомлений. Попробуйте позже.';
}

async function failure(response: Response) {
  const body: { code?: string; nextRequestAt?: string } = await response.json().catch(() => null) || {};
  const retryAfter = response.headers.get('Retry-After');
  const retrySeconds = retryAfter && /^\d+$/.test(retryAfter) ? Number(retryAfter) : 0;
  const nextRequestAt = typeof body.nextRequestAt === 'string' && Number.isFinite(Date.parse(body.nextRequestAt))
    ? body.nextRequestAt : retrySeconds > 0 && retrySeconds <= 86400
      ? new Date(Date.now() + retrySeconds * 1000).toISOString() : undefined;
  const fallback = response.status === 401 ? 'Войдите в аккаунт заново.'
    : response.status === 403 ? 'Не удалось подтвердить доступ. Обновите страницу.'
    : response.status >= 500 ? 'Сервис уведомлений временно недоступен. Попробуйте позже.'
    : 'Не удалось выполнить запрос.';
  return new NotificationError(messages[body.code ?? ''] || fallback, response.status, body.code, nextRequestAt);
}

async function request<T>(path: string, method = 'GET', body?: object, signal?: AbortSignal): Promise<T> {
  async function send() {
    const requestSignal = signal ? AbortSignal.any([signal, AbortSignal.timeout(12000)]) : AbortSignal.timeout(12000);
    const headers: Record<string, string> = {};
    if (method !== 'GET') headers['X-XSRF-TOKEN'] = await csrfToken();
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    return fetch(apiPath + path, {
      method, headers, signal: requestSignal, cache: 'no-store', body: JSON.stringify(body),
    });
  }
  let response = await send();
  if (response.status === 401) {
    signal?.throwIfAborted();
    await api.refresh();
    signal?.throwIfAborted();
    response = await send();
  }
  if (!response.ok) throw await failure(response);
  return response.json();
}

export const notifications = {
  channels: (signal?: AbortSignal) => request<Channels>('/me/channels', 'GET', undefined, signal),
  bindEmail: (email: string) => request<EmailRequest>('/me/channels/email/binding', 'POST', { email }),
  bindTelegram: () => request<TelegramRequest>('/me/channels/telegram/binding', 'POST'),
  setEnabled: <K extends Channel>(channel: K, enabled: boolean) =>
    request<Channels[K]>(`/me/channels/${channel}`, 'PATCH', { enabled }),
};

export async function confirmEmail(token: string) {
  const response = await fetch(apiPath + '/email/confirm', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ token }),
    signal: AbortSignal.timeout(12000),
    cache: 'no-store',
    credentials: 'omit',
    // Keep Origin on the POST while suppressing the referrer.
    mode: 'cors',
    redirect: 'error',
    referrerPolicy: 'no-referrer',
  });
  if (!response.ok) throw await failure(response);
  const result = await response.json().catch(() => null);
  if (result?.status !== 'CONFIRMED') throw new NotificationError('Не удалось подтвердить email.', response.status);
}

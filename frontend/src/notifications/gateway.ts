import type { NextRequest } from 'next/server';
import { isSameOrigin, problem, proxyPublicApi, proxyServiceRequest } from '../education/gateway';

const unavailable = 'Сервис уведомлений временно недоступен. Попробуйте позже.';
const api = 'notifications';

function origin() {
  return new URL(process.env.NOTIFICATION_API_URL || 'http://127.0.0.1:8084');
}

export function channelRoute(suffix: '' | '/email' | '/telegram' | '/email/binding' | '/telegram/binding' = '') {
  return (request: NextRequest) => proxyPublicApi(request, origin(), `${api}/me/channels${suffix}`, unavailable, ['Retry-After']);
}

export function confirmEmailRoute(request: NextRequest) {
  if (!isSameOrigin(request)) return problem(403, 'Откройте ссылку из письма на сайте платформы.');
  const contentType = request.headers.get('Content-Type')?.split(';', 1)[0].trim().toLowerCase();
  if (contentType !== 'application/json') return problem(400, 'Не удалось прочитать данные подтверждения.');
  return proxyServiceRequest(request, new URL(`/api/v1/${api}/email/confirm`, origin()), unavailable);
}

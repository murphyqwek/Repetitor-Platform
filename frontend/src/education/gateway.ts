import { timingSafeEqual } from 'node:crypto';
import type { NextRequest } from 'next/server';

export const educationOrigin = new URL(process.env.EDUCATION_API_URL || 'http://127.0.0.1:8081');

export function problem(status: number, detail: string) {
  return Response.json({ detail }, { status, headers: { 'Cache-Control': 'no-store' } });
}

export function isSameOrigin(request: NextRequest) {
  const host = request.headers.get('Host');
  const origin = host ? `${request.nextUrl.protocol}//${host}` : request.nextUrl.origin;
  return request.headers.get('Origin') === origin;
}

export function sessionToken(request: NextRequest): string | Response {
  const token = request.cookies.get('access_token')?.value;
  if (!token) return problem(401, 'Войдите в аккаунт.');
  if (request.method !== 'GET' && request.method !== 'HEAD') {
    const header = Buffer.from(request.headers.get('X-XSRF-TOKEN') || '');
    const cookie = Buffer.from(request.cookies.get('XSRF-TOKEN')?.value || '');
    if (!isSameOrigin(request) || !header.length || header.length !== cookie.length || !timingSafeEqual(header, cookie)) {
      return problem(403, 'Не удалось подтвердить запрос. Обновите страницу.');
    }
  }
  return token;
}

export const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export async function proxyPublicApi(request: NextRequest, origin: URL, path: string, serviceUnavailable: string,
                                    additionalResponseHeaders: readonly string[] = []) {
  const token = sessionToken(request);
  if (typeof token !== 'string') return token;
  const url = new URL('/api/v1/' + path, origin);
  url.search = request.nextUrl.search;
  return proxyServiceRequest(request, url, serviceUnavailable, token, additionalResponseHeaders);
}

export async function proxyServiceRequest(request: NextRequest, url: URL, serviceUnavailable: string,
                                          token?: string, additionalResponseHeaders: readonly string[] = []) {
  const headers = new Headers();
  if (token) headers.set('Authorization', `Bearer ${token}`);
  const type = request.headers.get('Content-Type');
  if (type) headers.set('Content-Type', type);
  const idempotencyKey = request.headers.get('Idempotency-Key');
  if (idempotencyKey) headers.set('Idempotency-Key', idempotencyKey);
  const options: RequestInit & { duplex?: 'half' } = {
    method: request.method, headers, cache: 'no-store', redirect: 'manual', signal: request.signal,
  };
  if (request.body) {
    options.body = request.body;
    options.duplex = 'half';
  }
  try {
    const upstream = await fetch(url, options);
    const responseHeaders = new Headers({ 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' });
    for (const name of ['Content-Type', 'Content-Disposition', ...additionalResponseHeaders]) {
      const value = upstream.headers.get(name);
      if (value) responseHeaders.set(name, value);
    }
    return new Response(upstream.body, { status: upstream.status, headers: responseHeaders });
  } catch {
    return problem(502, serviceUnavailable);
  }
}

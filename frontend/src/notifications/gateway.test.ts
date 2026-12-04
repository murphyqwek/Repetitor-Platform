// @vitest-environment node

import { NextRequest } from 'next/server';
import { afterEach, expect, it, vi } from 'vitest';
import { GET } from '../app/api/v1/notifications/me/channels/route';
import { POST as bindEmail } from '../app/api/v1/notifications/me/channels/email/binding/route';
import { POST as confirmEmail } from '../app/api/v1/notifications/email/confirm/route';

const base = 'http://localhost:3000';
const jwtCookie = 'access_token=profile-jwt; XSRF-TOKEN=csrf-token';

afterEach(() => vi.unstubAllEnvs());

it('forwards only the profile JWT on an authenticated channel read', async () => {
  vi.stubEnv('NOTIFICATION_API_URL', 'http://notification:8080');
  const upstream = vi.fn(async (_url: URL, _options: RequestInit) => Response.json({ email: {}, telegram: {} }));
  vi.stubGlobal('fetch', upstream);
  const url = base + '/api/v1/notifications/me/channels';

  expect((await GET(new NextRequest(url))).status).toBe(401);
  const response = await GET(new NextRequest(url, { headers: { Cookie: jwtCookie, Authorization: 'Bearer supplied-by-browser' } }));
  expect(response.status).toBe(200);
  expect(response.headers.get('Cache-Control')).toBe('private, no-store');
  const [target, init] = upstream.mock.calls[0];
  expect(target.href).toBe('http://notification:8080/api/v1/notifications/me/channels');
  expect(Object.fromEntries(new Headers(init.headers))).toEqual({ authorization: 'Bearer profile-jwt' });
});

it('requires CSRF on binding requests and preserves the server cooldown', async () => {
  const upstream = vi.fn(async (_url: URL, _opts: RequestInit) => Response.json(
    { code: 'EMAIL_BINDING_COOLDOWN', nextRequestAt: '2026-12-03T10:15:00Z' },
    { status: 429, headers: { 'Retry-After': '117' } },
  ));
  vi.stubGlobal('fetch', upstream);
  const url = base + '/api/v1/notifications/me/channels/email/binding';
  const headers = { Cookie: jwtCookie, Origin: base, 'Content-Type': 'application/json' };
  expect((await bindEmail(new NextRequest(url, { method: 'POST', headers }))).status).toBe(403);
  expect(upstream).not.toHaveBeenCalled();

  const payload = JSON.stringify({ email: 'student@example.org' });
  const response = await bindEmail(new NextRequest(url, {
    method: 'POST', headers: { ...headers, 'X-XSRF-TOKEN': 'csrf-token' }, body: payload,
  }));
  expect(response.status).toBe(429);
  expect(response.headers.get('Retry-After')).toBe('117');
  expect(await response.json()).toMatchObject({ nextRequestAt: '2026-12-03T10:15:00Z' });
  const [target, options] = upstream.mock.calls[0];
  expect(target.pathname).toBe('/api/v1/notifications/me/channels/email/binding');
  expect(await new Response(options.body).text()).toBe(payload);
});

it('forwards a same-origin confirmation without cookies, authorization headers or query parameters', async () => {
  const upstream = vi.fn(async (_url: URL, _opts: RequestInit) => Response.json(
    { status: 'CONFIRMED' }, { headers: { 'Set-Cookie': 'backend-cookie=secret' } },
  ));
  vi.stubGlobal('fetch', upstream);
  const url = base + '/api/v1/notifications/email/confirm?ignored=yes';
  const headers = { Cookie: jwtCookie, Authorization: 'Bearer browser-jwt', 'Content-Type': 'application/json' };
  expect((await confirmEmail(new NextRequest(url, {
    method: 'POST', headers: { ...headers, Origin: 'https://other.invalid' },
  }))).status).toBe(403);
  expect(upstream).not.toHaveBeenCalled();

  const body = JSON.stringify({ token: 'A'.repeat(43) });
  const response = await confirmEmail(new NextRequest(url, { method: 'POST', headers: { ...headers, Origin: base }, body }));
  expect(response.status).toBe(200);
  expect(response.headers.get('Set-Cookie')).toBeNull();
  const [target, options] = upstream.mock.calls[0];
  expect(target.pathname + target.search).toBe('/api/v1/notifications/email/confirm');
  expect(Object.fromEntries(new Headers(options.headers))).toEqual({ 'content-type': 'application/json' });
  expect(await new Response(options.body).text()).toBe(body);
});

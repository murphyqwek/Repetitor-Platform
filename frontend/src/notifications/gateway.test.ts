// @vitest-environment node

import { NextRequest } from 'next/server';
import { afterEach, expect, it, vi } from 'vitest';
import { POST as confirmEmail } from '../app/api/v1/notifications/email/confirm/route';

const base = 'http://localhost:3000';
const jwtCookie = 'access_token=profile-jwt; XSRF-TOKEN=csrf-token';

afterEach(() => vi.unstubAllEnvs());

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

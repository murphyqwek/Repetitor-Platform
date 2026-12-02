// @vitest-environment node

import { NextRequest } from 'next/server';
import { afterEach, expect, it, vi } from 'vitest';
import { GET, POST } from './route';

afterEach(() => vi.unstubAllGlobals());

const params = (...path: string[]) => ({ params: Promise.resolve({ path }) });
const base = 'http://localhost:3000';

it('forwards assignment reads with the session JWT and only public path segments', async () => {
  const fetch = vi.fn(async (_url: URL, _options: RequestInit) => Response.json({ items: [] }));
  vi.stubGlobal('fetch', fetch);
  const request = new NextRequest(base + '/assignment-api/data/tasks?scope=AVAILABLE', {
    headers: { Cookie: 'access_token=test-token', Authorization: 'Bearer from-browser' },
  });
  const response = await GET(request, params('tasks'));
  expect(response.status).toBe(200);
  expect(response.headers.get('Cache-Control')).toBe('private, no-store');
  const [url, options] = fetch.mock.calls[0];
  expect(url.pathname + url.search).toBe('/api/v1/tasks?scope=AVAILABLE');
  expect(new Headers(options.headers).get('Authorization')).toBe('Bearer test-token');
  expect((await GET(request, params('internal', 'v1', 'users'))).status).toBe(404);
  expect((await GET(request, params('tasks', '..', 'internal'))).status).toBe(404);
  expect(fetch).toHaveBeenCalledTimes(1);
});

it('checks CSRF on assignment writes before contacting the backend', async () => {
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  const request = new NextRequest(base + '/assignment-api/data/tasks', {
    method: 'POST', headers: { Cookie: 'access_token=test-token; XSRF-TOKEN=csrf-token', Origin: 'https://other.invalid' },
  });
  expect((await POST(request, params('tasks'))).status).toBe(403);
  expect(fetch).not.toHaveBeenCalled();
});

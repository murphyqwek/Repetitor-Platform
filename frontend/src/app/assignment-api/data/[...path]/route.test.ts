// @vitest-environment node

import { NextRequest } from 'next/server';
import { afterEach, expect, it, vi } from 'vitest';
import { POST } from './route';

afterEach(() => vi.unstubAllGlobals());

const params = (...path: string[]) => ({ params: Promise.resolve({ path }) });
const base = 'http://localhost:3000';

it('checks CSRF on assignment writes before contacting the backend', async () => {
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  const request = new NextRequest(base + '/assignment-api/data/tasks', {
    method: 'POST', headers: { Cookie: 'access_token=test-token; XSRF-TOKEN=csrf-token', Origin: 'https://other.invalid' },
  });
  expect((await POST(request, params('tasks'))).status).toBe(403);
  expect(fetch).not.toHaveBeenCalled();
});

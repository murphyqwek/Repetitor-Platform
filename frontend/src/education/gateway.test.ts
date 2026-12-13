// @vitest-environment node

import { NextRequest } from 'next/server';
import { expect, it } from 'vitest';
import { sessionToken } from './gateway';

function request(headers: Record<string, string>, method = 'POST') {
  return new NextRequest('http://localhost:3000/education-api/data/courses', {
    method, headers: {
      Host: '127.0.0.1:3000', Origin: 'http://127.0.0.1:3000',
      Cookie: 'access_token=example-token; XSRF-TOKEN=csrf-token',
      'X-XSRF-TOKEN': 'csrf-token', ...headers,
    },
  });
}

it('rejects cross-origin writes and writes without the matching CSRF header', () => {
  expect(sessionToken(request({ Origin: 'http://localhost:3001' }))).toHaveProperty('status', 403);
  expect(sessionToken(request({ 'X-XSRF-TOKEN': '' }))).toHaveProperty('status', 403);
});

import { StrictMode } from 'react';
import { render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { ConfirmEmail } from './ConfirmEmail';

const page = '/notifications/email/confirm';

afterEach(() => window.history.replaceState(null, '', '/'));

it('removes the fragment before posting the token once, including under StrictMode', async () => {
  const token = 'A'.repeat(43);
  window.history.replaceState(null, '', `${page}#token=${token}`);
  const fetch = vi.fn(async (_url: string, _options: RequestInit) => {
    expect(window.location.hash).toBe('');
    return Response.json({ status: 'CONFIRMED' });
  });
  vi.stubGlobal('fetch', fetch);
  render(<StrictMode><ConfirmEmail /></StrictMode>);

  expect(await screen.findByText('Email подтверждён.')).toBeVisible();
  expect(fetch).toHaveBeenCalledExactlyOnceWith('/api/v1/notifications/email/confirm', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ token }), credentials: 'omit', mode: 'cors',
    redirect: 'error', referrerPolicy: 'no-referrer',
  }));
});

it('makes no request for a malformed email link', async () => {
  window.history.replaceState(null, '', `${page}#token=invalid`);
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  render(<ConfirmEmail />);
  expect(await screen.findByRole('alert')).toHaveTextContent('Ссылка подтверждения недействительна');
  expect(fetch).not.toHaveBeenCalled();
  expect(window.location.hash).toBe('');
});

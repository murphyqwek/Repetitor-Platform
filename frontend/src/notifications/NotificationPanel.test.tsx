import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { NotificationPanel } from './NotificationPanel';
import { NotificationError, notifications, type Channels } from './client';

const unbound: Channels = {
  email: { bindingStatus: 'UNBOUND', enabled: false, expiresAt: null, maskedEmail: null, nextRequestAt: null },
  telegram: { bindingStatus: 'UNBOUND', enabled: false, expiresAt: null, botUrl: 'https://t.me/ExampleBot' },
};

it('enforces the cooldown returned by the email binding API', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-03T10:00:00Z'));
  try {
    vi.spyOn(notifications, 'channels').mockResolvedValue(unbound);
    const request = vi.spyOn(notifications, 'bindEmail').mockResolvedValue({
      status: 'PENDING', maskedEmail: 's***@example.org',
      expiresAt: '2026-12-03T12:00:00Z', nextRequestAt: '2026-12-03T10:05:00Z',
    });
    await act(async () => { render(<NotificationPanel />); });
    const email = within(screen.getByRole('region', { name: 'Email' }));
    fireEvent.change(email.getByLabelText('Адрес электронной почты'), { target: { value: 'student@example.org' } });
    await act(async () => { fireEvent.click(email.getByRole('button', { name: 'Отправить письмо' })); });
    expect(request).toHaveBeenCalledExactlyOnceWith('student@example.org');
    expect(email.getByText('Повтор через 5:00')).toBeVisible();
    expect(email.getByRole('button', { name: 'Отправить ещё раз' })).toBeDisabled();
    act(() => vi.advanceTimersByTime(300000));
    expect(email.getByRole('button', { name: 'Отправить ещё раз' })).toBeEnabled();
  } finally {
    vi.useRealTimers();
  }
});

it('refreshes Telegram binding on focus and discards the used code', async () => {
  const expiresAt = new Date(Date.now() + 7200000).toISOString();
  const bound: Channels = { ...unbound, telegram: { ...unbound.telegram, bindingStatus: 'BOUND', enabled: true } };
  vi.spyOn(notifications, 'channels').mockResolvedValueOnce(unbound).mockResolvedValue(bound);
  vi.spyOn(notifications, 'bindTelegram').mockResolvedValue({
    code: '7VK2M-P4QDX', expiresAt, botUrl: 'https://t.me/ExampleBot',
  });
  render(<NotificationPanel />);
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Получить код' }));
  const telegram = within(screen.getByRole('region', { name: 'Telegram' }));
  expect(await telegram.findByText('7VK2M-P4QDX')).toBeVisible();
  await user.click(telegram.getByRole('button', { name: 'Скопировать код' }));
  expect(await navigator.clipboard.readText()).toBe('7VK2M-P4QDX');

  fireEvent.focus(window);
  expect(await telegram.findByRole('button', { name: 'Выключить уведомления' })).toBeVisible();
  expect(telegram.queryByText('7VK2M-P4QDX')).not.toBeInTheDocument();
});

it('keeps the previous channel setting when a toggle fails', async () => {
  vi.spyOn(notifications, 'channels').mockResolvedValue({
    email: { ...unbound.email, bindingStatus: 'BOUND', enabled: true, maskedEmail: 's***@example.org' },
    telegram: { ...unbound.telegram, bindingStatus: 'BOUND', enabled: false },
  });
  const change = vi.spyOn(notifications, 'setEnabled').mockRejectedValue(new NotificationError('Сервис недоступен.', 503));
  render(<NotificationPanel />);
  const email = within(await screen.findByRole('region', { name: 'Email' }));
  await userEvent.click(email.getByRole('button', { name: 'Выключить уведомления' }));
  await waitFor(() => expect(email.getByRole('alert')).toHaveTextContent('Сервис недоступен.'));
  expect(change).toHaveBeenCalledExactlyOnceWith('email', false);
  expect(email.getByRole('button', { name: 'Выключить уведомления' })).toBeEnabled();
  expect(within(screen.getByRole('region', { name: 'Telegram' })).getByRole('button', { name: 'Включить уведомления' })).toBeEnabled();
});
